"""The files of a machine's disk as data: `Machine.list_files`."""
from __future__ import annotations

import stat
from typing import NamedTuple, Optional


class FileState(NamedTuple):
    """A file, directory or symbolic link on a machine's disk: one entry of `Machine.list_files`.

    path: its path.
    inode: its inode number. Hard links to one file have the same.
    type: "file", "directory", or "symlink".
    mode: its permission bits, such as `0o644`.
    links: the number of hard links to it.
    size: its size in bytes.
    modified: its modification time, in seconds since 1970.
    dirty_pages: the pages of the page cache that differ from the disk: for each page number, "dirty" or "writeback".
    is_durable: whether a power failure at this moment would leave the path, its contents, and its mode as they are.
    durable_size: its size after a power failure at this moment, or `None` if the path would not exist.
    is_unlinked: whether the program has removed the path, but the removal is not durable: a power failure would bring it back."""

    path: str
    inode: int
    type: str
    mode: int
    links: int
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
            lost = "not on disk" if self.durable_size is None else "contents or mode not durable"
            said.append(lost + (f" ({self.durable_size} bytes on disk)" if self.type == "file" and self.durable_size is not None else ""))
        return f"{stat.filemode(kind | self.mode)} {self.path}: {', '.join(said)}"
