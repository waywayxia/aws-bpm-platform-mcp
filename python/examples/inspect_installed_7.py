"""Read-only local stdio bridge using only the verified installer instance's Keychain item."""
import asyncio
import logging
from first_install_7 import LOCAL, item_for, package, require, target, select_build, verify_files
from aws_dynamic_mcp.profiles import ConsoleAdminGateway, GatewaySettings
from aws_dynamic_mcp.server import DynamicMcpServer, ServerSettings


class InstanceInspect(ConsoleAdminGateway):
    def __init__(self, instance, *, profile='inspect'):
        require(profile in ('inspect','modeling'), '不支持此管理通道')
        self.instance = instance
        super().__init__(GatewaySettings(LOCAL, timeout_seconds=90 if profile=='modeling' else 30), profile=profile,
                         username=None, password=None, excluded=set(), item=item_for(instance))

    async def _issue_sid(self):
        require(target() == self.instance, '实例已切换，请重新核验')
        return await super()._issue_sid()

    async def _send_cmd_form(self, form):
        require(target() == self.instance, '实例已切换，请重新核验')
        return await super()._send_cmd_form(form)


async def main():
    instance = target()
    select_build(instance[0])
    verify_files(instance[0], package())
    gateway = InstanceInspect(instance)
    await DynamicMcpServer(gateway, ServerSettings(transport='stdio')).run_stdio()


if __name__ == '__main__':
    logging.disable(logging.CRITICAL)
    try:
        asyncio.run(main())
    except Exception:
        raise SystemExit('请核对当前 7.1GA 实例、安装包和本实例钥匙串登记') from None
