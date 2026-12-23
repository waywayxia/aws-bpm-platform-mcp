from __future__ import annotations

from dataclasses import dataclass
from typing import Any
import re

from jsonschema import Draft202012Validator


TOOL_NAME_PATTERN = re.compile(r"^[A-Za-z0-9_-]{1,128}$")
RESERVED_TOOL_NAMES = {"aws_gateway_status"}


class CapabilityError(ValueError):
    """Raised when AWS returns an invalid capability definition."""


def _mapping(value: Any, field: str) -> dict[str, Any]:
    if not isinstance(value, dict):
        raise CapabilityError(f"{field} must be a JSON object")
    return value


def _optional_mapping(value: Any, field: str) -> dict[str, Any] | None:
    if value is None:
        return None
    return _mapping(value, field)


@dataclass(frozen=True, slots=True)
class Capability:
    action_code: str
    tool_name: str
    description: str
    input_schema: dict[str, Any]
    output_schema: dict[str, Any] | None
    version: str
    read_only: bool
    destructive: bool
    idempotent: bool
    open_world: bool

    @classmethod
    def from_dict(cls, raw: dict[str, Any]) -> "Capability":
        action_code = str(raw.get("actionCode", "")).strip()
        tool_name = str(raw.get("toolName", "")).strip()
        description = str(raw.get("description", "")).strip()
        version = str(raw.get("version", "1")).strip() or "1"

        if not action_code:
            raise CapabilityError("actionCode is required")
        if not TOOL_NAME_PATTERN.fullmatch(tool_name):
            raise CapabilityError(
                f"toolName {tool_name!r} must match {TOOL_NAME_PATTERN.pattern}"
            )
        if tool_name in RESERVED_TOOL_NAMES:
            raise CapabilityError(f"toolName is reserved: {tool_name}")
        if not description:
            raise CapabilityError(f"description is required for {tool_name}")

        input_schema = _mapping(raw.get("inputSchema"), "inputSchema")
        output_schema = _optional_mapping(raw.get("outputSchema"), "outputSchema")
        if input_schema.get("type") != "object":
            raise CapabilityError(f"inputSchema for {tool_name} must describe an object")
        if output_schema is not None and output_schema.get("type") != "object":
            raise CapabilityError(f"outputSchema for {tool_name} must describe an object")

        try:
            Draft202012Validator.check_schema(input_schema)
            if output_schema is not None:
                Draft202012Validator.check_schema(output_schema)
        except Exception as exc:
            raise CapabilityError(f"invalid JSON Schema for {tool_name}: {exc}") from exc

        annotations = raw.get("annotations") or {}
        if not isinstance(annotations, dict):
            raise CapabilityError(f"annotations for {tool_name} must be an object")

        read_only = bool(annotations.get("readOnlyHint", raw.get("readOnly", False)))
        destructive = bool(
            annotations.get("destructiveHint", raw.get("destructive", not read_only))
        )
        idempotent = bool(annotations.get("idempotentHint", raw.get("idempotent", False)))
        open_world = bool(annotations.get("openWorldHint", raw.get("openWorld", False)))

        return cls(
            action_code=action_code,
            tool_name=tool_name,
            description=description,
            input_schema=input_schema,
            output_schema=output_schema,
            version=version,
            read_only=read_only,
            destructive=destructive,
            idempotent=idempotent,
            open_world=open_world,
        )


@dataclass(frozen=True, slots=True)
class CapabilitySnapshot:
    version: str
    capabilities: tuple[Capability, ...]

    @classmethod
    def from_payload(cls, payload: Any) -> "CapabilitySnapshot":
        if not isinstance(payload, dict):
            raise CapabilityError("capabilities response data must be an object")

        version = str(payload.get("version", "")).strip()
        raw_items = payload.get("capabilities", payload.get("tools"))
        if not isinstance(raw_items, list):
            raise CapabilityError("capabilities response must contain a capabilities array")

        capabilities: list[Capability] = []
        names: set[str] = set()
        actions: set[str] = set()
        for raw in raw_items:
            if not isinstance(raw, dict):
                raise CapabilityError("each capability must be an object")
            if raw.get("enabled", True) is False:
                continue
            capability = Capability.from_dict(raw)
            if capability.tool_name in names:
                raise CapabilityError(f"duplicate toolName: {capability.tool_name}")
            if capability.action_code in actions:
                raise CapabilityError(f"duplicate actionCode: {capability.action_code}")
            names.add(capability.tool_name)
            actions.add(capability.action_code)
            capabilities.append(capability)

        if not version:
            version = "unversioned"
        return cls(version=version, capabilities=tuple(capabilities))

    def by_tool_name(self, name: str) -> Capability | None:
        return next((item for item in self.capabilities if item.tool_name == name), None)
