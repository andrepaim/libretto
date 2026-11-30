"""Where Phase 0 data lives. Nothing under the data directory is ever committed."""
from __future__ import annotations

import os
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]


def data_dir() -> Path:
    """The data directory: $LIBRETTO_DATA if set, otherwise <repository>/data."""
    override = os.environ.get("LIBRETTO_DATA")
    return Path(override).expanduser().resolve() if override else REPO_ROOT / "data"


def recording_dir(librivox_id: int | str) -> Path:
    return data_dir() / "recordings" / str(librivox_id)


def text_dir(gutenberg_id: int | str) -> Path:
    return data_dir() / "texts" / str(gutenberg_id)


def models_dir() -> Path:
    return data_dir() / "models"


def labels_dir() -> Path:
    return data_dir() / "labels"
