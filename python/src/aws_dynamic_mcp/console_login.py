"""Native AWS 7 console sign-in for an explicitly configured administrator."""
import re

import httpx
from cryptography.exceptions import UnsupportedAlgorithm
from cryptography.hazmat.primitives.asymmetric import padding, rsa

from .aws_gateway import AwsGatewayError


async def load_console_key(client: httpx.AsyncClient, origin: str) -> rsa.RSAPublicKey:
    response = await client.get(origin + '/commons/js/rsa/rsa.pwd.public.js', timeout=10)
    response.raise_for_status()
    match = re.search(r'''\brsa_n\s*=\s*['"]([a-fA-F0-9]+)['"]''', response.text)
    if not match:
        raise ValueError('Missing console public key')
    return rsa.RSAPublicNumbers(65537, int(match.group(1), 16)).public_key()


async def sign_in(origin: str, username: str, password: str) -> str:
    # Never reuse a business cookie jar or forward credentials through redirects.
    try:
        async with httpx.AsyncClient(trust_env=False, follow_redirects=False, timeout=15) as client:
            key = await load_console_key(client, origin)
            encrypted = key.encrypt(password.encode('utf-8'), padding.PKCS1v15()).hex()
            response = await client.post(origin + '/r/jd', headers={'Origin': origin, 'Referer': origin + '/'}, data={
                'cmd': 'CONSOLE_ADMIN_LOGIN', 'userid': username, 'pwd': encrypted,
                'pwdEncode': 'RSA', 'deviceType': 'pc', 'timeZone': '-8',
            })
            response.raise_for_status()
            body = response.json()
            if isinstance(body, dict) and body.get('result') == 'ok' and body.get('success') is not False:
                data = body.get('data')
                if not isinstance(data, dict) or any(container.get(flag) for container in (body, data)
                        for flag in ('challenge', 'mfaRequired', 'captchaRequired', 'passwordExpired')):
                    raise ValueError('Interactive sign-in required')
                sid = data.get('sid')
                if isinstance(sid, str) and sid.strip():
                    return sid.strip()
    except (httpx.HTTPError, ValueError, OverflowError, UnsupportedAlgorithm):
        pass
    raise AwsGatewayError('平台控制台未确认管理员登录，请通过原生页面核对认证要求', error_code='ADMIN_AUTH_FAILED')
