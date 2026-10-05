using System.Diagnostics;
using System.IO;

namespace Footprint.App;

internal static class Shell
{
    /// <summary>Opens an http(s) URL in the default browser, or a local file/folder in Explorer.</summary>
    public static void OpenUrl(string target)
    {
        var ok = Uri.TryCreate(target, UriKind.Absolute, out var uri) &&
                 (uri.Scheme == Uri.UriSchemeHttp || uri.Scheme == Uri.UriSchemeHttps || (uri.IsFile && (File.Exists(target) || Directory.Exists(target))));
        if (!ok) return; // never hand arbitrary strings (e.g. from site data) to the shell
        try { Process.Start(new ProcessStartInfo(target) { UseShellExecute = true }); }
        catch (System.ComponentModel.Win32Exception) { }
    }
}
