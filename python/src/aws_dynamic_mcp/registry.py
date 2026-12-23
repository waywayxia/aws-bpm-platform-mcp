from __future__ import annotations

import asyncio
import logging

from .aws_gateway import AwsGatewayClient
from .models import Capability, CapabilitySnapshot


logger = logging.getLogger(__name__)


class CapabilityRegistry:
    def __init__(self, client: AwsGatewayClient) -> None:
        self._client = client
        self._snapshot = CapabilitySnapshot(version="unavailable", capabilities=())
        self._refresh_lock = asyncio.Lock()
        self._last_error: str | None = None

    @property
    def snapshot(self) -> CapabilitySnapshot:
        return self._snapshot

    @property
    def last_error(self) -> str | None:
        return self._last_error

    def get(self, tool_name: str) -> Capability | None:
        return self._snapshot.by_tool_name(tool_name)

    async def refresh(self) -> bool:
        async with self._refresh_lock:
            try:
                new_snapshot = await self._client.fetch_capabilities()
            except Exception as exc:
                self._last_error = str(exc)
                raise

            changed = new_snapshot != self._snapshot
            self._snapshot = new_snapshot
            self._last_error = None
            if changed:
                logger.info(
                    "Loaded AWS capability version %s with %d tools",
                    new_snapshot.version,
                    len(new_snapshot.capabilities),
                )
            return changed
