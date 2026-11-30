$ErrorActionPreference = 'Stop'

# Use the current Windows user's Credential Manager. The credential value arrives on stdin.
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
using System.Text;

public static class LuminaVault {
    private const int Generic = 1;
    private const int PersistLocally = 2;
    private const int MaxBlobBytes = 2560;
    private const int NotFound = 1168;

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct Credential {
        public int Flags;
        public int Type;
        public string TargetName;
        public string Comment;
        public System.Runtime.InteropServices.ComTypes.FILETIME LastWritten;
        public int BlobSize;
        public IntPtr Blob;
        public int Persist;
        public int AttributeCount;
        public IntPtr Attributes;
        public string TargetAlias;
        public string UserName;
    }

    [DllImport("Advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true, ExactSpelling = true)]
    private static extern bool CredReadW(string name, int type, int flags, out IntPtr credential);

    [DllImport("Advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true, ExactSpelling = true)]
    private static extern bool CredWriteW(ref Credential credential, int flags);

    [DllImport("Advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true, ExactSpelling = true)]
    private static extern bool CredDeleteW(string name, int type, int flags);

    [DllImport("Advapi32.dll", ExactSpelling = true)]
    private static extern void CredFree(IntPtr credential);

    public static int Read(string name) {
        IntPtr pointer;
        if (!CredReadW(name, Generic, 0, out pointer)) return Failure();
        try {
            var credential = (Credential)Marshal.PtrToStructure(pointer, typeof(Credential));
            if (credential.BlobSize < 1 || credential.BlobSize > MaxBlobBytes || credential.Blob == IntPtr.Zero) {
                return 2;
            }
            byte[] bytes = new byte[credential.BlobSize];
            try {
                Marshal.Copy(credential.Blob, bytes, 0, bytes.Length);
                Console.Write(Encoding.ASCII.GetString(bytes));
            } finally {
                Array.Clear(bytes, 0, bytes.Length);
            }
            return 0;
        } finally {
            CredFree(pointer);
        }
    }

    public static int Write(string name) {
        string value = Console.In.ReadToEnd();
        if (value.Length < 1 || value.Length > MaxBlobBytes) return 2;
        byte[] bytes = Encoding.ASCII.GetBytes(value);
        GCHandle pinned = GCHandle.Alloc(bytes, GCHandleType.Pinned);
        try {
            var credential = new Credential {
                Type = Generic,
                TargetName = name,
                UserName = "LuminaRead",
                BlobSize = bytes.Length,
                Blob = pinned.AddrOfPinnedObject(),
                Persist = PersistLocally
            };
            return CredWriteW(ref credential, 0) ? 0 : Failure();
        } finally {
            Array.Clear(bytes, 0, bytes.Length);
            pinned.Free();
        }
    }

    public static int Delete(string name) {
        return CredDeleteW(name, Generic, 0) ? 0 : Failure();
    }

    private static int Failure() {
        return Marshal.GetLastWin32Error() == NotFound ? 3 : 2;
    }
}
'@

$slot = 'org.litehubs.luminaread.yandex/@SLOT@'
exit ([LuminaVault]::@OPERATION@($slot))
