"""The files of a machine's disk as data: `Machine.list_files`."""
from __future__ import annotations

import stat
from typing import NamedTuple, Optional


class FileState(NamedTuple):
    """A file, directory or symbolic link on a machine's disk: one entry of `Machine.list_files`.

    path: file path.
    inode: inode number (shared by hard links to the same file).
    type: "file", "directory", or "symlink".
    mode: permission bits, such as `0o644`.
    links: number of hard links to the file.
    user: ID of the owning user.
    group: ID of the owning group.
    size: size in bytes.
    modified: modification time, in seconds since 1970.
    dirty_pages: page cache pages that differ from disk, mapping each page number to "dirty" or "writeback".
    is_durable: whether a power failure right now would leave the path, contents, mode, and owner unchanged.
    durable_size: size after a power failure right now, or `None` if the path would not exist.
    is_unlinked: whether the program has removed the path without the removal being durable, so a power failure would restore it."""

    path: str
    inode: int
    type: str
    mode: int
    links: int
    user: int
    group: int
    size: int
    modified: float
    dirty_pages: dict[int, str]
    is_durable: bool
    durable_size: Optional[int]
    is_unlinked: bool

    def __str__(self) -> str:
        kind = {"directory": stat.S_IFDIR, "symlink": stat.S_IFLNK}.get(self.type, stat.S_IFREG)
        said = [f"inode {self.inode}"] + ([f"{self.size} bytes"] if self.type == "file" else [])
        if self.links > 1 and self.type == "file":
            said.append(f"{self.links} links")
        for state in ("dirty", "writeback"):
            if count := list(self.dirty_pages.values()).count(state):
                said.append(f"{count} {'page' if count == 1 else 'pages'} {state}")
        if self.is_unlinked:
            said.append("removed, removal not durable")
        elif not self.is_durable:
            lost = "not on disk" if self.durable_size is None else "contents, mode, or owner not durable"
            said.append(lost + (f" ({self.durable_size} bytes on disk)" if self.type == "file" and self.durable_size is not None else ""))
        return f"{stat.filemode(kind | self.mode)} {self.path}: {', '.join(said)}"
