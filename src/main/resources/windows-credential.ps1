$ErrorActionPreference = 'Stop'

# Remove only the credential created by older LuminaRead versions for this profile.
Add-Type -TypeDefinition @'
using System.Runtime.InteropServices;

public static class LuminaVault {
    private const int Generic = 1;
    private const int NotFound = 1168;

    [DllImport("Advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true, ExactSpelling = true)]
    private static extern bool CredDeleteW(string name, int type, int flags);

    public static int Delete(string name) {
        if (CredDeleteW(name, Generic, 0)) return 0;
        return Marshal.GetLastWin32Error() == NotFound ? 3 : 2;
    }
}
'@

$slot = 'org.litehubs.luminaread.yandex/@SLOT@'
exit ([LuminaVault]::Delete($slot))
