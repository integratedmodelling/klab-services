"""Client views of a Runtime digital twin in the caller's selected context."""
from __future__ import annotations

from dataclasses import dataclass

from .async_client import AsyncContext
from .client import Context
from .commits import AsyncCommitInspector, CommitInspector
from .graph import AsyncGraphBrowser, GraphBrowser


@dataclass(frozen=True, slots=True)
class DigitalTwin:
    """The remote twin identified by a bound context. Reads retain its selection."""

    context: Context

    @property
    def id(self) -> str:
        return self.context.id

    @property
    def knowledge_graph(self) -> GraphBrowser:
        if isinstance(self.context, AsyncContext):
            return AsyncGraphBrowser(self.context)
        return GraphBrowser(self.context)

    @property
    def commits(self) -> CommitInspector | AsyncCommitInspector:
        """Inspect a known cached commit from the root context."""
        if isinstance(self.context, AsyncContext):
            return AsyncCommitInspector(self.context)
        return CommitInspector(self.context)
