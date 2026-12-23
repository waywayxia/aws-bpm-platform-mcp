"""Process-local tool selection. Platform authorization remains mandatory."""
import os
import re
from typing import Any
from urllib.parse import urlsplit

import httpx

from .aws_gateway import AwsGatewayClient, AwsGatewayError, GatewaySettings
from .models import CapabilitySnapshot
from .admin_keychain import AdminItem, LOCAL

ADMIN_ENV = ('AWS_MCP_ADMIN_SID', 'AWS_MCP_ADMIN_SID_URL',
             'AWS_MCP_ADMIN_BASIC_USER', 'AWS_MCP_ADMIN_BASIC_PASSWORD',
             'AWS_MCP_ADMIN_USER', 'AWS_MCP_ADMIN_PASSWORD', 'AWS_MCP_ADMIN_KEYCHAIN')
BUSINESS = frozenset({
    'form.runtime.get', 'form.runtime.save', 'form.grid.list', 'form.grid.save', 'form.grid.remove', 'dw.query',
    'process.start.check', 'instance.start', 'process.status.get', 'process.revoke',
    'task.list.mine', 'task.complete', 'task.claim', 'task.undo', 'task.collaborate',
})
APPLICATIONS = frozenset({
    'app.get', 'app.create', 'app.restart', 'app.distribute', 'app.package.upload',
    'app.install', 'app.upgrade', 'app.plugin_listener.get', 'app.plugin_listener.set',
})


MODELING = frozenset({
    'model.list', 'model.discover', 'model.impact', 'model.plan', 'model.validate', 'model.apply',
    'form.describe', 'process.describe', 'process.version.list', 'process.version.create_draft',
    'dictionary.get', 'dictionary.create', 'form.configure.key_dictionary', 'form.configure.grid_dictionary',
})
GUARD_APP = 'com.awspaas.user.apps.txguard7'
GUARD_READ = frozenset({GUARD_APP + '_' + action for action in ('status','catalog','preview','records','history','statistics')})
GUARD_MODELS = frozenset({'model.list','model.discover','model.plan','model.validate','model.apply'})
DEFINITIONS_CMD = 'com.awspaas.user.apps.tools.mcpserver_manage_definition'
DIAGNOSTIC_SEED_CMD = 'com.awspaas.user.apps.tools.mcpserver_seed_modeling_tools'
DIAGNOSTICS = frozenset({'diagnostic.txguard.rules','diagnostic.txguard.errors','diagnostic.transaction.snapshot', 'diagnostic.thread.snapshot',
                         'diagnostic.log.files', 'diagnostic.log.tail', 'diagnostic.process.snapshot'})


# Narrow, explicitly selected local stdio surface. Exclude raw logs, thread dumps and all writes.
INSPECT = frozenset({'model.list', 'model.discover', 'model.impact', 'form.describe', 'process.describe',
                     'process.version.list', 'app.get', 'app.plugin_listener.get', 'dictionary.get',
                     'diagnostic.txguard.rules', 'diagnostic.txguard.errors', 'diagnostic.transaction.snapshot',
                     'diagnostic.process.snapshot'})


class ProfileGateway(AwsGatewayClient):
    def __init__(self, settings, *, profile: str, transport=None):
        self._write_cmd = None
        self._profile = profile
        self._allowed = {'business': BUSINESS, 'modeling': MODELING, 'app-admin': APPLICATIONS, 'maintenance': DIAGNOSTICS, 'guard-models': GUARD_MODELS, 'inspect': INSPECT}[profile]
        self._inspected = {}
        super().__init__(settings, transport=transport, trust_env=False)

    async def _request_cmd(self, command, params):
        # Maintenance is a script-only client. Do not expose definition writes as MCP tools.
        discovery = command == self.settings.capabilities_cmd
        execute = command == self.settings.execute_cmd and params.get('actionCode') in self._allowed
        preview = command == DEFINITIONS_CMD and params == {'action': 'sync_preview'}
        if self._profile in ('guard-models', 'inspect', 'modeling', 'business') and not (discovery or execute):
            raise AwsGatewayError('当前通道未开放该操作', error_code='PROFILE_FORBIDDEN')
        if self._profile == 'maintenance':
            apply = (command == DEFINITIONS_CMD and params.get('action') == 'sync_apply'
                     and params.get('confirm') == 'SYNC_SELECTED_TOOLS'
                     and set(params) == {'action', 'confirm', 'actionCodes', 'previewId'})
            seed = command == DIAGNOSTIC_SEED_CMD and params == {'confirm': 'SEED_DIAGNOSTIC_TOOLS'}
            if not (discovery or execute or preview or command in GUARD_READ or (command == self._write_cmd and (apply or seed))):
                raise AwsGatewayError('当前通道未开放该操作', error_code='PROFILE_FORBIDDEN')
        readonly = discovery or preview or command in GUARD_READ or (execute and params.get('actionCode') in DIAGNOSTICS | {
            'app.get', 'app.plugin_listener.get', 'process.start.check', 'process.status.get', 'task.list.mine',
            'form.runtime.get', 'form.grid.list', 'dw.query', 'model.list', 'model.discover',
            'model.impact', 'process.describe', 'form.describe', 'dictionary.get', 'process.version.list'
        })
        sid = await self._get_sid()
        for attempt in range(2):
            try:
                return await self._send_cmd_form(self._build_cmd_form(command, params, sid))
            except AwsGatewayError as exc:
                expired = exc.status_code == 401 or exc.error_code in {
                    'INVALID_SESSION', 'SESSION_INVALID', 'SESSION_EXPIRED', 'SESSION_TIMEOUT', '401'
                }
                if not expired or exc.status_code == 403 or exc.error_code in {'403', 'FORBIDDEN'} or not self._can_auto_sid():
                    raise
                if self._sid == sid:
                    self._sid = None
                if attempt or not readonly:
                    raise
                sid = await self._get_sid()

    async def fetch_capabilities(self) -> CapabilitySnapshot:
        if self._profile == 'inspect':
            self._inspected = {}
        snapshot = await super().fetch_capabilities()
        if self._profile == 'inspect':
            visible = tuple(t for t in snapshot.capabilities if t.action_code in INSPECT
                            and t.read_only and not t.destructive and not t.open_world)
            self._inspected = {t.action_code: t.version for t in visible}
            return CapabilitySnapshot(snapshot.version, visible)
        if self._profile == 'maintenance':
            # Catalog comparison needs every entry. Execution stays restricted to diagnostics.
            return snapshot
        return CapabilitySnapshot(snapshot.version, tuple(
            item for item in snapshot.capabilities if item.action_code in self._allowed
        ))

    async def execute(self, *, action_code: str, version: str, arguments: dict[str, Any]) -> Any:
        if self._profile == 'inspect' and self._inspected.get(action_code) != version:
            raise AwsGatewayError('只读工具尚未发现或版本已变更', error_code='PROFILE_FORBIDDEN')
        if action_code not in self._allowed:
            raise AwsGatewayError('当前通道未开放该操作', error_code='PROFILE_FORBIDDEN')
        return await super().execute(action_code=action_code, version=version, arguments=arguments)


class AdminServiceGateway(ProfileGateway):
    """Use an independently provisioned backend issuer. Never send its credentials to BPM."""
    def __init__(self, settings, *, ordinary_sids, transport=None, profile='app-admin'):
        super().__init__(settings, profile=profile, transport=transport)
        self._ordinary_sids = ordinary_sids

    async def _issue_sid(self) -> str:
        try:
            # Separate cookie jar, fixed payload and bounded timeout. No UID from tool inputs.
            async with httpx.AsyncClient(trust_env=False, timeout=10, follow_redirects=False) as issuer:
                response = await issuer.post(self.settings.sid_url, json={'type': 'backend'},
                    auth=httpx.BasicAuth(self.settings.sid_basic_user, self.settings.sid_basic_password))
                response.raise_for_status()
                body = response.json()
                if not isinstance(body, dict) or body.get('result') not in (None, 'ok'):
                    raise ValueError()
                sid = self._extract_sid(body)
                if not sid or sid in self._ordinary_sids:
                    raise ValueError()
                return sid
        except (httpx.HTTPError, ValueError, AwsGatewayError):
            raise AwsGatewayError('独立管理员会话服务未返回可用会话', error_code='ADMIN_AUTH_FAILED') from None


class ConsoleAdminGateway(ProfileGateway):
    """One native account per configured target. Login failure stops this client."""
    def __init__(self, settings, *, profile, username, password, excluded, item=None):
        super().__init__(settings, profile=profile)
        self._item = item
        self._console_user = username
        self._console_password = password
        self._excluded = excluded
        self._login_failed = False

    def forget_login(self):
        """Keep only the active session for the interactive console, without automatic sign-in."""
        self._item = None
        self._console_password = None
        self._console_user = None
        self._login_failed = True

    def _can_auto_sid(self):
        return self._console_password is not None or self._item is not None

    async def _issue_sid(self):
        from .console_login import sign_in
        if not self._login_failed:
            self._login_failed = True
            if self._item is not None:
                sid = await self._item.sign_in()
            else:
                sid = await sign_in(self.settings.base_url, self._console_user, self._console_password)
            if sid not in self._excluded:
                self._login_failed = False
                return sid
        raise AwsGatewayError('请重新确认独立管理员登录配置', error_code='ADMIN_AUTH_FAILED')

    async def close(self):
        self.forget_login()
        self._sid = None
        self._excluded = set()
        await super().close()


def _console(profile, url, timeout, username, password, excluded):
    if not username.strip() or not password:
        raise ValueError('Configure both console user and password for this target')
    return ConsoleAdminGateway(GatewaySettings(url, timeout_seconds=timeout), profile=profile,
                               username=username.strip(), password=password, excluded=excluded)


def remote_origin(name):
    if not re.fullmatch(r'[A-Z][A-Z0-9_]{0,31}', name) or name == 'LOCAL':
        raise ValueError('Invalid remote administrator target name')
    url = os.getenv(f'AWS_MCP_REMOTE_{name}_URL','')
    if not url or any(c.isspace() or c in '\\?#' for c in url):
        raise ValueError('Invalid target URL')
    parsed = urlsplit(url)
    tunnel = parsed.scheme == 'http' and parsed.hostname == '127.0.0.1' and parsed.port not in (None,0,8088)
    if (not parsed.hostname or parsed.username is not None or parsed.path not in ('','/') or
            parsed.port == 0 or (parsed.scheme != 'https' and not tunnel)):
        raise ValueError('Use an HTTPS origin or an approved loopback tunnel on a separate port')
    return url.rstrip('/')


def keychain_client(target, profile, timeout, excluded):
    origin = LOCAL if target == 'LOCAL' else remote_origin(target)
    if target != 'LOCAL' and not origin.startswith('https://'):
        raise ValueError('Saved remote logins require an HTTPS origin')
    if profile not in ('maintenance','app-admin','guard-models','inspect'):
        raise ValueError('Management profiles only')
    return ConsoleAdminGateway(GatewaySettings(origin,timeout_seconds=timeout), profile=profile,
                               username=None,password=None,excluded=excluded,item=AdminItem(target, origin))


def remote_admin(name: str, *, profile: str, timeout: float = 60, write_cmd: str | None = None,
                 ordinary_sid: str | None = None) -> ProfileGateway:
    """A dedicated short-lived session per target. No issuer, fallback or URL override."""
    url = remote_origin(name)
    if profile not in ('maintenance', 'app-admin') or (write_cmd is not None and
            (profile != 'maintenance' or write_cmd != DEFINITIONS_CMD)):
        raise ValueError('Unsupported remote operation')
    prefix = f'AWS_MCP_REMOTE_{name}_'
    sid = os.getenv(prefix + 'ADMIN_SID', '').strip()
    username = os.getenv(prefix+'ADMIN_USER', '')
    password = os.getenv(prefix+'ADMIN_PASSWORD', '')
    keychain = os.getenv(prefix+'ADMIN_KEYCHAIN','')
    if sum(map(bool,(sid,username or password,keychain))) != 1:
        raise ValueError('Choose one remote administrator credential source')
    other = {v.strip() for k,v in os.environ.items() if k != prefix+'ADMIN_SID' and
             (k in ('AWS_MCP_SID','AWS_MCP_ADMIN_SID') or k.startswith('AWS_MCP_REMOTE_') and k.endswith('_ADMIN_SID'))}
    other.add((ordinary_sid or '').strip())
    if sid and sid in other:
        raise ValueError('Separate sessions required for each environment')
    if keychain:
        if keychain != '1':
            raise ValueError('Invalid Keychain setting')
        client = keychain_client(name,profile,timeout,other)
    else:
        client = (ProfileGateway(GatewaySettings(url, sid=sid, timeout_seconds=timeout), profile=profile)
                  if sid else _console(profile, url, timeout, username, password, other))
    client._write_cmd = write_cmd
    return client


def local_app_admin(endpoint: str | None = None, *, ordinary_sid: str | None = None,
                    timeout: float = 320) -> ProfileGateway:
    return _admin('app-admin', endpoint, ordinary_sid, timeout)


def local_inspect(endpoint: str | None = None, *, ordinary_sid=None) -> ProfileGateway:
    return _admin('inspect', endpoint, ordinary_sid, 30)


def local_maintenance(*, timeout: float = 60, write_cmd: str | None = None) -> ProfileGateway:
    if write_cmd not in (None, DEFINITIONS_CMD, DIAGNOSTIC_SEED_CMD):
        raise ValueError('Unknown maintenance operation')
    client = _admin('maintenance', None, None, timeout)
    client._write_cmd = write_cmd
    return client


def _admin(profile, endpoint, ordinary_sid, timeout):
    local = LOCAL
    if endpoint and endpoint.rstrip('/') != local:
        raise ValueError('app-admin is restricted to local 7.1GA at ' + local)
    sid, url, user, password, native_user, native_password, keychain = (os.getenv(key, '') for key in ADMIN_ENV)
    ordinary = {(ordinary_sid or '').strip(), os.getenv('AWS_MCP_SID', '').strip()}
    ordinary.update(v.strip() for k,v in os.environ.items() if k.startswith('AWS_MCP_REMOTE_') and k.endswith('_ADMIN_SID'))
    if keychain:
        if keychain != '1' or any((sid,url,user,password,native_user,native_password)):
            raise ValueError('Choose one administrator credential source')
        return keychain_client('LOCAL',profile,timeout,ordinary)
    if native_user or native_password:
        if any((sid, url, user, password)):
            raise ValueError('Configure exactly one complete admin credential source')
        return _console(profile, local, timeout, native_user, native_password, ordinary)
    if url or user or password:
        if sid or not (url and user.strip() and password) or ':' in user:
            raise ValueError('Configure exactly one complete admin credential source')
        parsed = urlsplit(url)
        if (parsed.scheme != 'https' or not parsed.hostname or parsed.username is not None
                or parsed.query or parsed.fragment or any(c.isspace() for c in url)):
            raise ValueError('Administrator session service requires a trusted HTTPS URL without credentials or query')
        if url == os.getenv('AWS_MCP_SID_URL'):
            raise ValueError('Use a separate administrator issuer endpoint')
        settings = GatewaySettings(local, sid_type='backend', sid_url=url, sid_basic_user=user,
                                   sid_basic_password=password, timeout_seconds=timeout)
        return AdminServiceGateway(settings, ordinary_sids=ordinary, profile=profile)
    sid = sid.strip()
    if not sid:
        raise ValueError('app-admin requires AWS_MCP_ADMIN_SID or an independent administrator session service')
    if sid in ordinary:
        raise ValueError('Do not share business and management sessions')
    return ProfileGateway(GatewaySettings(local, sid=sid, timeout_seconds=timeout), profile=profile)
