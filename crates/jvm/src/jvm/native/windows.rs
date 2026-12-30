//! Native methods that only a JDK for Windows has: those of `java.nio.file`, which are the system's own calls by name,
//! and some of `java.io`. A handle is the number of an open file, as elsewhere; that of a search in a directory is the
//! list's number.

use crate::jvm::link::{call, VIRTUAL};
use crate::jvm::native::files::{label, Code, DESCRIPTOR, IO_EXCEPTION, PAGE};
use crate::jvm::native::sys::{Begins, Sys, What};
use crate::jvm::{Do, Element, If, Ins, Jvm, Ref, Ty};
use crate::memory::Order;
use Ins::*;

const DISPATCHER: &str = "sun/nio/fs/WindowsNativeDispatcher";
const AND: Ins = Do(Ty::Int, self::Do::And);
const OR: Ins = Do(Ty::Int, self::Do::Or);
/// In the mode that the kernel here has: a directory; and may be written to.
const DIRECTORY: i64 = 0o040000;
const WRITABLE: i64 = 0o222;
/// Tenths of a millionth of a second from 1601 to 1970.
const SINCE: i64 = 116_444_736_000_000_000;
/// What `GetVolumeInformation` says of NTFS: capitals are kept but don't matter, any letter will do in a name, files have
/// lists of who may what, and further streams of bytes.
const NTFS: i64 = 0x1 | 0x2 | 0x4 | 0x8 | 0x4_0000;

impl Jvm {
    pub(crate) fn windows_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let io = self.throw_io(IO_EXCEPTION);
        Some(match (class, method) {
            (DISPATCHER, _) => return self.windows_dispatcher(method),
            ("java/io/WinNTFileSystem", _) => return self.windows_file_system(method),
            ("sun/nio/ch/FileDispatcherImpl", _) => return self.windows_channel(method),
            ("sun/nio/ch/FileKey", "initIDs()V") => vec![Return],
            ("sun/nio/ch/FileKey", "init(Ljava/io/FileDescriptor;)V") => {
                let mut code = self.file_key(1, 2);
                for (at, field) in [(28, "dwVolumeSerialNumber"), (44, "nFileIndexHigh"), (48, "nFileIndexLow")] {
                    let put = self.put(class, field, "J");
                    code.add(&[Local(0)]).add(&int_at(2, at)).add(&[Const(0), put]);
                }
                code.add(&[Local(2), Free, Return]).end()
            }
            ("sun/nio/ch/FileKey", "init(Ljava/io/FileDescriptor;[I)V") => {
                let mut code = self.file_key(0, 2);
                for (i, at) in [(0, 28), (1, 44), (2, 48)] {
                    code.add(&[Local(1), Const(i)]).add(&int_at(2, at)).add(&[PutElement(Element::Int)]);
                }
                code.add(&[Local(2), Free, Return]).end()
            }
            ("java/io/FileCleanable", "cleanupClose0(IJ)V") => {
                Code::new(&[Local(1), Sys(Sys::Close)]).or(io, &[]).add(&[Return]).end()
            }
            // Whether the system may ask the user something when a disk isn't there.
            ("sun/io/Win32ErrorMode", "setErrorMode(J)J") => vec![ConstWide(0), ReturnWide],
            // The registry knows no file's type.
            ("sun/nio/fs/RegistryFileTypeDetector", "queryStringValue(JJ)Ljava/lang/String;") => {
                vec![Const(0), ReturnValue]
            }
            ("sun/security/provider/NativeSeedGenerator", "nativeGenerateSeed([B)Z") => {
                vec![Local(0), Const(0), Local(0), Length, Sys(Sys::Random), Const(1), ReturnValue]
            }
            ("sun/net/dns/ResolverConfigurationImpl", "init0()V") => vec![Return],
            // Who is to be asked for names is the same as on Linux: nobody is there, and the JDK asks the kernel instead.
            ("sun/net/dns/ResolverConfigurationImpl", "loadDNSconfig0()V") => {
                let text = "Ljava/lang/String;";
                let mut set =
                    |field, to: &str| [self.refer(Ref::Text(to.into())), self.field_of(0xb3, class, field, text)];
                [&set("os_searchlist", "")[..], &set("os_nameservers", "127.0.0.53")[..], &[Return]].concat()
            }
            // It would wait until a network card gets another address. That never happens: whoever asks need not go on.
            ("sun/net/dns/ResolverConfigurationImpl", "notifyAddrChange0()I") => vec![Const(1), ReturnValue],
            ("java/lang/ProcessEnvironment", "environmentBlock()Ljava/lang/String;") => {
                // Every process on Windows has this one; `ProcessBuilder` adds it where a program took it away.
                const ROOT: &str = "SystemRoot=C:\\Windows";
                let is_root = |e: &String| e.split('=').next().is_some_and(|n| n.eq_ignore_ascii_case("SystemRoot"));
                let root = (!self.environment.iter().any(is_root)).then_some(ROOT);
                let block = self.environment.iter().map(|e| &**e).chain(root).map(|e| format!("{e}\0")).collect();
                vec![self.refer(Ref::Text(block)), ReturnValue]
            }
            _ => return None,
        })
    }

    /// Asks which file the descriptor in one local has open, into memory whose address goes to the other.
    fn file_key(&mut self, descriptor: u16, to: u16) -> Code {
        let io = self.throw_io(IO_EXCEPTION);
        let mut code = Code::new(&[Const(64), Allocate, SetLocal(to), Local(descriptor)]);
        code.add(&self.descriptor_number())
            .add(&[Local(to), Sys(Sys::Attributes { path: false })])
            .or(io, &[])
            .add(&[Pop(1)]);
        code
    }

    fn windows_file_system(&mut self, method: &str) -> Option<Vec<Ins>> {
        let path = self.get("java/io/File", "path", "Ljava/lang/String;");
        let bytes = self.refer(call(VIRTUAL, "java/lang/String", "getBytes()[B"));
        let io = self.throw_io(IO_EXCEPTION);
        let file = [Local(1), path, bytes];
        let stat = Sys(Sys::Stat { path: true });
        let no = [Const(0), ReturnValue];
        let yes = [Const(1), ReturnValue];
        // The mode goes to local 5; no, if nothing is there.
        let mut code = Code::new(&[]);
        let mode = |code: &mut Code| {
            code.add(&file).add(&[stat, If(self::If::Lt, label(8)), SetLocal(5)]);
        };
        let is_directory = |to: u32| [Local(5), Const(DIRECTORY), AND, If(self::If::Ne, label(to))];
        // Only files are ever kept from being written to.
        let protect = |code: &mut Code, off: u32| {
            mode(code);
            code.add(&is_directory(8)).add(&file).add(&[Local(5), Const(!WRITABLE), AND]);
            code.add(&[Sys(Sys::Mode), If(self::If::Lt, label(8))]).add(&yes);
            code.mark(off).add(&file).add(&[Local(5), Const(WRITABLE), OR, Sys(Sys::Mode)]);
            code.add(&[If(self::If::Lt, label(8))]).add(&yes).mark(8).add(&no).end()
        };
        Some(match method {
            "initIDs()V" => vec![Return],
            // Without the drive. The first is A.
            "getDriveDirectory(I)Ljava/lang/String;" => {
                let root = self.refer(Ref::Text("\\".into()));
                code.add(&[Local(1), Const(3), IfTwo(self::If::Ne, label(0)), root, ReturnValue]).mark(0);
                code.add(&no).end()
            }
            "listRoots0()I" => vec![Const(1 << 2), ReturnValue],
            "getNameMax0(Ljava/lang/String;)I" => vec![Const(255), ReturnValue],
            // To write (2) is kept only from who would write to a file.
            "checkAccess0(Ljava/io/File;I)Z" => {
                mode(&mut code);
                code.add(&[Local(2), Const(2), AND, If(self::If::Eq, label(0))]).add(&is_directory(0));
                code.add(&[Local(5), Const(WRITABLE), AND, If(self::If::Eq, label(8))]).mark(0).add(&yes);
                code.mark(8).add(&no).end()
            }
            // It is there (1), a file (2), a directory (4), hidden (8).
            "getBooleanAttributes0(Ljava/io/File;)I" => {
                code.add(&file).add(&[Sys(Sys::AttributesOf), SetLocal(5), Local(5), If(self::If::Lt, label(8))]);
                code.add(&[Local(5), Const(2), AND, Const(4), Do(Ty::Int, self::Do::Mul)]);
                code.add(&[Local(5), Const(0x10), AND, If(self::If::Eq, label(0)), Const(5), OR, ReturnValue]);
                code.mark(0).add(&[Const(3), OR, ReturnValue]).mark(8).add(&no).end()
            }
            "setReadOnly0(Ljava/io/File;)Z" => protect(&mut code, 7),
            // To read or run is always allowed.
            "setPermission0(Ljava/io/File;IZZ)Z" => {
                code.add(&[Local(2), Const(2), IfTwo(self::If::Eq, label(0)), Local(3), ReturnValue]).mark(0);
                code.add(&[Local(3), If(self::If::Eq, label(1))]);
                mode(&mut code);
                code.add(&is_directory(8)).add(&[Goto(label(7))]).mark(1);
                protect(&mut code, 7)
            }
            // JDK 21 takes the protection off first, and doesn't put it back; later ones do only if asked to by a
            // property, and put it back if it was in vain.
            "delete0(Ljava/io/File;)Z" | "delete0(Ljava/io/File;Z)Z" => {
                let remove = |directory| Sys(Sys::Remove { directory });
                let asks = method.contains(";Z");
                code.add(&file).add(&[Sys(Sys::StatItself), If(self::If::Lt, label(8)), SetLocal(5)]);
                code.add(&file)
                    .add(&[Sys(Sys::AttributesItself), Const(0x10), AND, If(self::If::Ne, label(1))])
                    .add(&[Local(5), Const(WRITABLE), AND, If(self::If::Ne, label(0))]);
                if asks {
                    code.add(&[Local(2), If(self::If::Eq, label(0))]);
                }
                code.add(&file).add(&[Local(5), Const(WRITABLE), OR, Sys(Sys::Mode), Pop(1)]);
                code.add(&file).add(&[remove(false), If(self::If::Lt, label(2))]).add(&yes).mark(2);
                if asks {
                    code.add(&file).add(&[Local(5), Sys(Sys::Mode), Pop(1)]);
                }
                code.add(&no).mark(0).add(&file).add(&[remove(false), If(self::If::Lt, label(8))]).add(&yes);
                code.mark(1).add(&file).add(&[remove(true), If(self::If::Lt, label(8))]).add(&yes);
                code.mark(8).add(&no).end()
            }
            "rename0(Ljava/io/File;Ljava/io/File;)Z" => {
                code.add(&file).add(&[Local(2), path, bytes, Const(0), Sys(Sys::Move), If(self::If::Lt, label(8))]);
                code.add(&yes).mark(8).add(&no).end()
            }
            "getFinalPath0(Ljava/lang/String;)Ljava/lang/String;" => {
                code.add(&[Local(1), bytes, Sys(Sys::Real { must: true })]).or(io, &[]).add(&[Pop(1), SetLocal(2)]);
                let text = self.text_of(2);
                code.add(&text).add(&[ReturnValue]).end()
            }
            _ => return self.file_system(method),
        })
    }

    /// Throws a WindowsException with the error's number, of an answer below zero.
    fn throw_windows(&mut self) -> u32 {
        self.throw_numbered("sun/nio/fs/WindowsException")
    }

    /// Paths are addresses of letters in two bytes each, and an error is a WindowsException with its number.
    fn windows_dispatcher(&mut self, method: &str) -> Option<Vec<Ins>> {
        let throw = self.throw_windows();
        let stat = |path| Sys(Sys::Stat { path });
        let attributes = |path| Sys(Sys::Attributes { path });
        let close = |n: u16| [Local(n), Sys(Sys::Close), Pop(1)];
        let mut code = Code::new(&[]);
        let mut simple = |ins: &[Ins]| Some(code.add(ins).or(throw, &[]).add(&[Return]).end());
        Some(match method {
            "initIDs()V" => vec![Return],
            "CreateFile0(JIIJII)J" => {
                code.add(&[Local(0), Local(2), Local(3), Local(6), Local(7), Sys(Sys::Create)]).or(throw, &[]);
                code.add(&[Const(0), ReturnWide]).end()
            }
            "CloseHandle(J)V" => return simple(&[Local(0), Sys(Sys::Close)]),
            "DeleteFile0(J)V" => return simple(&[Local(0), Sys(Sys::Remove { directory: false })]),
            "RemoveDirectory0(J)V" => return simple(&[Local(0), Sys(Sys::Remove { directory: true })]),
            "CreateDirectory0(JJ)V" => return simple(&[Local(0), Const(0o777), Sys(Sys::MakeDirectory)]),
            "CreateHardLink0(JJ)V" => return simple(&[Local(2), Local(0), Sys(Sys::Link)]),
            // Whoever runs the program may, as an administrator does: a script can have it fail (ENOPRIVILEGE).
            "CreateSymbolicLink0(JJI)V" => {
                return simple(&[Local(0), Local(2), Local(4), Const(1), AND, Sys(Sys::MakeLinkFor)])
            }
            "DeviceIoControlGetReparsePoint(JJI)V" => return simple(&[Local(0), Local(2), Sys(Sys::LinkData)]),
            "MoveFileEx0(JJI)V" => {
                return simple(&[Local(0), Local(2), Local(4), Const(1), AND, Sys(Sys::Move)]);
            }
            // Simple: whoever runs a program may do everything with every file, but for writing to one that is only to be
            // read. So what a file says of it is empty, and says yes to all.
            "GetFileSecurity0(JIJI)I" => {
                code.add(&[Local(0), stat(true)]).or(throw, &[]).add(&[Local(5), Const(20)]);
                code.add(&[IfTwo(self::If::Lt, label(0)), Local(5), ReturnValue]).mark(0);
                code.add(&[Const(20), ReturnValue]).end()
            }
            "AccessCheck(JJIIIII)Z" => vec![Const(1), ReturnValue],
            // They only lead to the token of who runs it, which is something that can be closed.
            "GetCurrentProcess()J" => vec![ConstWide(-1), ReturnWide],
            "GetCurrentThread()J" => vec![ConstWide(-2), ReturnWide],
            "OpenThreadToken(JIZ)J" => vec![ConstWide(0), ReturnWide],
            "OpenProcessToken(JI)J" | "DuplicateTokenEx(JI)J" => {
                code.add(&[Sys(Sys::Make(What::Counter))]).or(throw, &[]).add(&[Const(0), ReturnWide]).end()
            }
            // Simple: without holes, so that a file has all its bytes on the disk.
            "DeviceIoControlSetSparse(J)V" => vec![Return],
            // A new port if there is no directory to join to one.
            "CreateIoCompletionPort(JJJ)J" => {
                code.add(&[Local(0), Const(-1), IfTwo(self::If::Ne, label(0)), Sys(Sys::Make(What::Port))])
                    .or(throw, &[]);
                code.add(&[Const(0), ReturnWide]).mark(0).add(&[Local(2), Local(0), Local(4), Sys(Sys::JoinPort)]);
                code.or(throw, &[]).add(&[Pop(1), Local(2), Const(0), ReturnWide]).end()
            }
            "GetQueuedCompletionStatus0(JLsun/nio/fs/WindowsNativeDispatcher$CompletionStatus;)V" => {
                const TOLD: &str = "sun/nio/fs/WindowsNativeDispatcher$CompletionStatus";
                code.add(&[Local(0), Sys(Sys::TakeDone)]).or(throw, &[]);
                for (n, field) in [(3, "error"), (4, "bytesTransferred")] {
                    code.add(&[SetLocal(n), Local(2), Local(n), self.put(TOLD, field, "I")]);
                }
                let put = self.put(TOLD, "completionKey", "J");
                code.add(&[SetLocal(5), Local(2), Local(5), Const(0), put, Pop(1), Return]).end()
            }
            "PostQueuedCompletionStatus(JJ)V" => return simple(&[Local(0), Local(2), Sys(Sys::Post)]),
            // For all that there is to be told of; the count at the last address but one is for calls that wait.
            "ReadDirectoryChangesW(JJIZIJJ)V" => {
                let begin = Sys(Sys::Begin(Begins::Changes));
                return simple(&[Local(0), Local(9), Local(2), Local(4), Local(5), begin]);
            }
            "CancelIo(J)V" => return simple(&[Local(0), Sys(Sys::Cancel)]),
            // It waits until what was cancelled is over, which it is already.
            "GetOverlappedResult(JJ)I" => vec![Const(0), ReturnValue],
            "CreateEvent(ZZ)J" => {
                code.add(&[Sys(Sys::Make(What::Counter))]).or(throw, &[]).add(&[Const(0), ReturnWide]).end()
            }
            "GetFileSizeEx(J)J" => {
                code.add(&[Local(0), stat(false)]).or(throw, &[]).add(&[Pop(4), Const(0), ReturnWide]).end()
            }
            // As long as where its reader is.
            "SetEndOfFile(J)V" => {
                code.add(&[Local(0), Const(0), Const(1), Sys(Sys::Seek)]).or(throw, &[]).add(&[SetLocal(2)]);
                code.add(&[Local(0), Local(2), Sys(Sys::Resize)]).or(throw, &[]).add(&[Return]).end()
            }
            "GetFileInformationByHandle0(JJ)V" => return simple(&[Local(0), Local(2), attributes(false)]),
            "GetFileAttributesEx0(JJ)V" => return simple(&[Local(0), Local(2), attributes(true)]),
            "GetFileAttributes0(J)I" => {
                code.add(&[Local(0), Sys(Sys::AttributesItself)]).or(throw, &[]).add(&[ReturnValue]).end()
            }
            "SetFileAttributes0(JI)V" => return simple(&[Local(0), Local(2), Sys(Sys::SetAttributes)]),
            // When it was made, read and written; -1 leaves it. One time is kept here, the last.
            "SetFileTime0(JJJJ)V" => {
                let of_unix = [ConstWide(SINCE), Do(Ty::Long, self::Do::Sub), ConstWide(100)];
                code.add(&[LocalWide(6), ConstWide(-1), Compare(Ty::Long, 0), If(self::If::Ne, label(0)), Return])
                    .mark(0);
                code.add(&[Local(0), LocalWide(6)]).add(&of_unix).add(&[Do(Ty::Long, self::Do::Mul), Pop(1)]);
                code.add(&[Sys(Sys::TimeOf)]).or(throw, &[]).add(&[Return]).end()
            }
            // What is found first is told at once, the rest by who asks for the next.
            "FindFirstFile0(JLsun/nio/fs/WindowsNativeDispatcher$FirstFile;)V" => {
                const FIRST: &str = "sun/nio/fs/WindowsNativeDispatcher$FirstFile";
                let (handle, name) = (self.put(FIRST, "handle", "J"), self.put(FIRST, "name", "Ljava/lang/String;"));
                let text = self.text_of(5);
                code.add(&[Local(0), Sys(Sys::Find)]).or(throw, &[]).add(&[SetLocal(3), Const(64), Allocate]);
                code.add(&[SetLocal(4), Local(3), Local(4), Sys(Sys::NextFound), Pop(1), Local(2)]);
                code.add(&int_at(4, 0)).add(&[self.put(FIRST, "attributes", "I"), Local(4), Free]);
                code.add(&[Local(2), Local(3), Const(0), handle, Local(3), Sys(Sys::NextName), SetLocal(5)]);
                code.add(&[Local(2)]).add(&text).add(&[name, Return]).end()
            }
            "FindFirstFile1(JJ)J" => {
                code.add(&[Local(0), Sys(Sys::Find)]).or(throw, &[]).add(&[SetLocal(4), Local(4), Local(2)]);
                code.add(&[Sys(Sys::NextFound), Pop(1), Local(4), Sys(Sys::NextName), Pop(1), Local(4), Const(0)]);
                code.add(&[ReturnWide]).end()
            }
            "FindNextFile0(JJ)Ljava/lang/String;" => {
                let text = self.text_of(4);
                code.add(&[Local(0), Sys(Sys::NamesLeft), If(self::If::Ne, label(0)), Const(0), ReturnValue]);
                code.mark(0).add(&[Local(0), Local(2), Sys(Sys::NextFound), Pop(1), Local(0), Sys(Sys::NextName)]);
                code.add(&[SetLocal(4)]).add(&text).add(&[ReturnValue]).end()
            }
            "FindFirstStream0(JLsun/nio/fs/WindowsNativeDispatcher$FirstStream;)V" => {
                const FIRST: &str = "sun/nio/fs/WindowsNativeDispatcher$FirstStream";
                let (handle, name) = (self.put(FIRST, "handle", "J"), self.put(FIRST, "name", "Ljava/lang/String;"));
                let text = self.text_of(5);
                code.add(&[Local(0), Sys(Sys::Streams)]).or(throw, &[]).add(&[SetLocal(3)]);
                // A directory may have none.
                code.add(&[Local(3), Sys(Sys::NamesLeft), If(self::If::Ne, label(0)), Local(3), Sys(Sys::Forget)]);
                code.add(&[Pop(1), Local(2), ConstWide(-1), handle, Return]).mark(0);
                code.add(&[Local(2), Local(3), Const(0), handle, Local(3), Sys(Sys::NextName), SetLocal(5)]);
                code.add(&[Local(2)]).add(&text).add(&[name, Return]).end()
            }
            "FindNextStream0(J)Ljava/lang/String;" => {
                let text = self.text_of(4);
                code.add(&[Local(0), Sys(Sys::NamesLeft), If(self::If::Ne, label(0)), Const(0), ReturnValue]);
                code.mark(0).add(&[Local(0), Sys(Sys::NextName), SetLocal(4)]).add(&text).add(&[ReturnValue]).end()
            }
            "FindClose(J)V" => return simple(&[Local(0), Sys(Sys::Forget)]),
            // Read and written a piece at a time, for all to see, the time and the protection last. While that goes on
            // nobody else may open the new file. Simple: whoever takes the last argument to call it off isn't heard.
            "CopyFileEx0(JJIJ)V" => {
                const PIECE: i64 = 1 << 20;
                let create = |path, access, shares, how, more| {
                    [Local(path), Const(access), Const(shares), how, Const(more), Sys(Sys::Create)]
                };
                let fails = [SetLocal(12), Goto(label(9))];
                let fail_or_on = |code: &mut Code, n: u32| {
                    code.add(&[Dup(1, 0), If(self::If::Ge, label(n))]).add(&fails).mark(n);
                };
                // A link itself, if that is what is wanted (0x800). Simple: in one step.
                code.add(&[Local(4), Const(0x800), AND, If(self::If::Eq, label(8))]);
                code.add(&[Local(0), Sys(Sys::AttributesItself)]).or(throw, &[]);
                code.add(&[Const(0x400), AND, If(self::If::Eq, label(8)), Local(0), Local(2), Sys(Sys::Clone)]);
                code.or(throw, &[]).add(&[Return]).mark(8);
                code.add(&create(0, 0x8000_0000, 3, Const(3), 0)).or(throw, &[]).add(&[SetLocal(7)]);
                code.add(&[Local(7), stat(false), Pop(1), SetLocal(8), Pop(3), SetLocal(9)]);
                // Not if something is there (1), or in its stead.
                code.add(&[Local(4), Const(1), AND, If(self::If::Ne, label(0)), Const(2), Goto(label(1))]);
                code.mark(0).add(&[Const(1)]).mark(1).add(&[SetLocal(10)]);
                code.add(&create(2, 0x4000_0000, 0, Local(10), 0)).add(&[SetLocal(10), Local(10)]);
                code.add(&[If(self::If::Ge, label(2))]).add(&close(7)).add(&[Local(10), Call(throw)]).mark(2);
                code.add(&[Const(PIECE), Allocate, SetLocal(11)]).mark(3);
                code.add(&[Local(7), Const(0), Local(11), Const(PIECE), Sys(Sys::Read { at: false })]);
                fail_or_on(&mut code, 4);
                code.add(&[SetLocal(12), Local(12), If(self::If::Eq, label(6)), Local(10), Const(0), Local(11)]);
                code.add(&[Local(12), Sys(Sys::Write { at: false })]);
                fail_or_on(&mut code, 5);
                code.add(&[Pop(1), Goto(label(3))]).mark(6);
                code.add(&[Local(7), Local(10), Sys(Sys::CopyStreams), Pop(1)]);
                code.add(&[Local(10), Local(9), Sys(Sys::TimeOf), Pop(1), Local(10), Local(8), Const(0o777), AND]);
                code.add(&[Sys(Sys::ModeOf), Pop(1), Local(11), Free]).add(&close(7)).add(&close(10)).add(&[Return]);
                // There is no half of a copy.
                code.mark(9).add(&[Local(11), Free]).add(&close(7)).add(&close(10));
                code.add(&[Local(2), Sys(Sys::Remove { directory: false }), Pop(1), Local(12), Call(throw)]).end()
            }
            "GetLogicalDrives()I" => vec![Const(1 << 2), ReturnValue],
            // A disk (3) is C only; else there is no such drive (1).
            "GetDriveType0(J)I" => {
                code.add(&[Const(0), Local(0), GetAt(Element::Char, Order::Plain), Const(0x20), OR]);
                code.add(&[Const('c' as i64), IfTwo(self::If::Eq, label(0)), Const(1), ReturnValue]).mark(0);
                code.add(&[Const(3), ReturnValue]).end()
            }
            "GetVolumePathName0(J)Ljava/lang/String;" => vec![self.refer(Ref::Text("C:\\".into())), ReturnValue],
            "GetVolumeInformation0(JLsun/nio/fs/WindowsNativeDispatcher$VolumeInformation;)V" => {
                const VOLUME: &str = "sun/nio/fs/WindowsNativeDispatcher$VolumeInformation";
                for (field, text) in [("fileSystemName", "NTFS"), ("volumeName", "")] {
                    let text = self.refer(Ref::Text(text.into()));
                    code.add(&[Local(2), text, self.put(VOLUME, field, "Ljava/lang/String;")]);
                }
                for (field, n) in [("volumeSerialNumber", crate::disk::windows::VOLUME as i64), ("flags", NTFS)] {
                    code.add(&[Local(2), Const(n), self.put(VOLUME, field, "I")]);
                }
                code.add(&[Return]).end()
            }
            "GetDiskFreeSpaceEx0(JLsun/nio/fs/WindowsNativeDispatcher$DiskFreeSpace;)V"
            | "GetDiskFreeSpace0(JLsun/nio/fs/WindowsNativeDispatcher$DiskFreeSpace;)V" => {
                code.add(&[Local(0), Sys(Sys::Space)]).or(throw, &[]).add(&[Pop(1), SetLocal(3), SetLocal(4)]);
                code.add(&[Const(512), SetLocal(5)]);
                for n in [3, 4] {
                    let times = Do(Ty::Long, self::Do::Mul);
                    code.add(&[Local(n), Const(0), ConstWide(PAGE), times, Pop(1), SetLocal(n)]);
                }
                let room = [("freeBytesAvailable", 3), ("totalNumberOfBytes", 4), ("totalNumberOfFreeBytes", 3)];
                let sectors = [("bytesPerSector", 5)];
                for (field, n) in if method.contains("SpaceEx") { &room[..] } else { &sectors[..] } {
                    let put = self.put("sun/nio/fs/WindowsNativeDispatcher$DiskFreeSpace", field, "J");
                    code.add(&[Local(2), Local(*n), Const(0), put]);
                }
                code.add(&[Return]).end()
            }
            // By its letters alone: nobody looks what is there.
            "GetFullPathName0(J)Ljava/lang/String;" => {
                code.add(&[Local(0), Sys(Sys::Whole)]).or(throw, &[]).add(&[SetLocal(2)]);
                let text = self.text_of(2);
                code.add(&text).add(&[ReturnValue]).end()
            }
            "GetFinalPathNameByHandle(J)Ljava/lang/String;" => {
                let concat = call(VIRTUAL, "java/lang/String", "concat(Ljava/lang/String;)Ljava/lang/String;");
                let (begins, concat) = (self.refer(Ref::Text(r"\\?\".into())), self.refer(concat));
                code.add(&[Local(0), Sys(Sys::PathOf)]).or(throw, &[]).add(&[Pop(1), SetLocal(2), begins]);
                let text = self.text_of(2);
                code.add(&text).add(&[concat, ReturnValue]).end()
            }
            // Null for one that it doesn't know.
            "FormatMessage(I)Ljava/lang/String;" => {
                for (i, (_, number, text)) in (0..).zip(self.system.errors()) {
                    let text = self.refer(Ref::Text(text.into()));
                    code.add(&[Local(0), Const(number), IfTwo(self::If::Ne, label(i)), text, ReturnValue]);
                    code.mark(i);
                }
                code.add(&[Const(0), ReturnValue]).end()
            }
            _ => return None,
        })
    }

    fn windows_channel(&mut self, method: &str) -> Option<Vec<Ins>> {
        let io = self.throw_io(IO_EXCEPTION);
        Some(match method {
            "allocationGranularity0()J" => vec![ConstWide(65_536), ReturnWide],
            // To the end or not: that is said with each write, by a place that no file has.
            "write0(Ljava/io/FileDescriptor;JIZ)I" => {
                let file = [&[Local(0)][..], &self.descriptor_number(), &[Const(0), Local(1), Local(3)]].concat();
                let mut code = Code::new(&[Local(4), If(self::If::Ne, label(0))]);
                code.add(&file).add(&[Sys(Sys::Write { at: false }), Goto(label(1))]).mark(0);
                code.add(&file).add(&[Const(-1), Sys(Sys::Write { at: true })]).mark(1).or(io, &[]);
                code.add(&[ReturnValue]).end()
            }
            "duplicateHandle(J)J" => {
                Code::new(&[Local(0), Sys(Sys::Twin)]).or(io, &[]).add(&[Const(0), ReturnWide]).end()
            }
            "close0(Ljava/io/FileDescriptor;)V" => {
                let mut code = Code::new(&[Local(0)]);
                code.add(&self.descriptor_number()).add(&[Sys(Sys::Close)]).or(io, &[]).add(&[Return]).end()
            }
            "maxDirectTransferSize0()I" => vec![Const(i32::MAX as i64 - 1), ReturnValue],
            // Bytes in a sector. Simple: what goes around the system's memory goes through it here.
            "setDirect0(Ljava/io/FileDescriptor;Ljava/nio/CharBuffer;)I" => vec![Const(512), ReturnValue],
            // Each part by a call of its own.
            "readv0(Ljava/io/FileDescriptor;JI)J" => self.parts(Sys::Read { at: false }),
            "writev0(Ljava/io/FileDescriptor;JIZ)J" => self.parts(Sys::Write { at: false }),
            _ => return self.channel(method),
        })
    }

    /// An address of so many places, each an address and a length, two longs.
    fn parts(&mut self, what: Sys) -> Vec<Ins> {
        let io = self.throw_io(IO_EXCEPTION);
        let get = |at: i64| [&[Const(0)][..], &place(1, at), &[GetAt(Element::Wide, Order::Plain)]].concat();
        let mut code = Code::new(&[Const(0), SetLocal(6)]);
        code.mark(0)
            .add(&[Local(3), If(self::If::Le, label(1)), Local(0)])
            .add(&self.descriptor_number())
            .add(&[Const(0)]);
        code.add(&get(0)).add(&get(8));
        if let Sys::Write { .. } = what {
            code.add(&[Local(4), If(self::If::Eq, label(3)), Const(-1), Sys(Sys::Write { at: true })]);
            code.add(&[Goto(label(4))]).mark(3).add(&[Sys(what)]).mark(4);
        } else {
            code.add(&[Sys(what)]);
        }
        code.or(io, &[]).add(&[SetLocal(7)]);
        code.add(&[Local(6), Local(7), Do(Ty::Int, self::Do::Add), SetLocal(6), Local(7)]).add(&get(8));
        code.add(&[IfTwo(self::If::Lt, label(1))]).add(&place(1, 16)).add(&[SetLocal(1)]);
        code.add(&[Inc(3, -1), Goto(label(0))]).mark(1);
        // The end is -1, if anything was asked for.
        if let Sys::Read { .. } = what {
            code.add(&[Local(6), Local(3), Do(Ty::Int, self::Do::Add), If(self::If::Eq, label(2)), Local(6)]);
            code.add(&[If(self::If::Ne, label(2)), ConstWide(-1), ReturnWide]).mark(2);
        }
        code.add(&[Local(6), Const(0), ReturnWide]).end()
    }

    /// Instead of a descriptor its number: which field that is in is the system's matter.
    pub(crate) fn descriptor_number(&mut self) -> Vec<Ins> {
        if self.system.is_windows() {
            vec![self.get(DESCRIPTOR, "handle", "J"), Pop(1)]
        } else {
            vec![self.get(DESCRIPTOR, "fd", "I")]
        }
    }

    /// Puts the number on top into the descriptor below it.
    pub(crate) fn put_descriptor_number(&mut self) -> Vec<Ins> {
        if self.system.is_windows() {
            vec![Const(0), self.put(DESCRIPTOR, "handle", "J")]
        } else {
            vec![self.put(DESCRIPTOR, "fd", "I")]
        }
    }
}

/// The int that is so far behind the address in this local.
fn int_at(address: u16, further: i64) -> [Ins; 8] {
    let [a, b, c, d, e, f] = place(address, further);
    [Const(0), a, b, c, d, e, f, GetAt(Element::Int, Order::Plain)]
}

/// The address that is so far behind the one in this local.
fn place(address: u16, further: i64) -> [Ins; 6] {
    [Local(address), Const(0), Const(further), Const(0), Do(Ty::Long, self::Do::Add), Pop(1)]
}
