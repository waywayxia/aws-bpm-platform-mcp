"""Only this application's explicitly enrolled macOS generic-password item per target."""
import json
import sys
import subprocess
from dataclasses import dataclass

from .aws_gateway import AwsGatewayError

LOCAL = 'http://127.0.0.1:8088'
_ACCOUNT = 'console-admin-v1'


def _backend():
    if sys.platform != 'darwin':
        raise RuntimeError('macOS required')
    from keyring.backends.macOS import Keyring
    if Keyring.priority <= 0:
        raise RuntimeError('macOS Keychain unavailable')
    return Keyring()


def _error():
    return AwsGatewayError('钥匙串操作未完成，请检查授权和目标配置', error_code='KEYCHAIN_UNAVAILABLE')


@dataclass(frozen=True)
class AdminItem:
    name: str
    origin: str

    @property
    def service(self):
        return f'com.awspaas.mcp7.console:{self.name}:{self.origin}'

    def registered(self):
        """Check only item metadata. Never request the password or print the result."""
        if sys.platform != 'darwin':
            return None
        try:
            result = subprocess.run(
                ['/usr/bin/security', 'find-generic-password', '-s', self.service, '-a', _ACCOUNT],
                stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                timeout=5, check=False)
        except (OSError, subprocess.TimeoutExpired):
            return None
        return {0: True, 44: False}.get(result.returncode)

    def save(self, user, password):
        if not user.strip() or not password:
            raise ValueError('Incomplete administrator login')
        try:
            _backend().set_password(self.service, _ACCOUNT, json.dumps([user.strip(),password]))
        except Exception:
            raise _error() from None

    def remove(self):
        try:
            _backend().delete_password(self.service, _ACCOUNT)
        except Exception:
            raise _error() from None

    async def sign_in(self):
        from .console_login import sign_in
        try:
            value = _backend().get_password(self.service, _ACCOUNT)
            if value is not None:
                pair = json.loads(value)
                if not isinstance(pair, list) or len(pair)!=2 or not all(isinstance(v,str) and v for v in pair):
                    raise ValueError()
        except Exception:
            raise _error() from None
        if value is None:
            raise AwsGatewayError('该目标尚未配置钥匙串', error_code='KEYCHAIN_NOT_CONFIGURED')
        return await sign_in(self.origin, *pair)
