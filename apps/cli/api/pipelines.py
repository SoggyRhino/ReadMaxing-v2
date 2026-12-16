import urllib.parse
from api.client import EdgeClient
from typing import Any


def create_pipeline(
    client: EdgeClient,
    *,
    name: str,
    description: str | None,
    steps: list[dict[str, str]],
) -> dict[str, Any]:
    return client.post(
        "/pipelines",
        {
            "name": name,
            "description": description,
            "steps": steps,
        },
    )


def list_pipelines(
    client: EdgeClient,
    *,
    page: int = 1,
    limit: int = 20,
) -> dict[str, Any]:
    return client.get("/pipelines", params={"page": page, "limit": limit})


def get_pipeline(client: EdgeClient, pipeline_id: str) -> dict[str, Any]:
    encoded_id = urllib.parse.quote(pipeline_id, safe="")
    return client.get(f"/pipelines/{encoded_id}")
