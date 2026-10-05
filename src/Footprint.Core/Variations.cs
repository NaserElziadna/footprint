namespace Footprint.Core;

/// <summary>Generates likely alternative spellings of a username (as Aliens Eye and username_searcher do).</summary>
public static class Variations
{
    private static readonly char[] Separators = ['.', '_', '-'];

    public static IReadOnlyList<string> For(string username, int max = 24)
    {
        username = Username.Normalize(username);
        var parts = username.Split(Separators, StringSplitOptions.RemoveEmptyEntries);
        var set = new List<string>();
        void Add(string s)
        {
            if (s != username && Username.IsValid(s) && !set.Contains(s, StringComparer.OrdinalIgnoreCase)) set.Add(s);
        }

        if (parts.Length > 1)
        {
            Add(string.Concat(parts));
            foreach (var sep in Separators) Add(string.Join(sep, parts));
            var reversed = parts.Reverse().ToArray();
            Add(string.Concat(reversed));
            foreach (var sep in Separators) Add(string.Join(sep, reversed));
            Add(parts[0][0] + string.Concat(parts.Skip(1)));               // jdoe
            Add(parts[0] + parts[^1][0]);                                   // johnd
            Add(parts[0][0] + "." + string.Join(".", parts.Skip(1)));       // j.doe
        }
        var core = string.Concat(parts);
        Add(core.ToLowerInvariant());
        Add("the" + core);
        Add(core + "official");
        Add("real" + core);
        Add(core + "_");
        Add("_" + core);
        foreach (var n in new[] { "1", "01", "123", DateTime.Now.Year.ToString(), (DateTime.Now.Year % 100).ToString() })
            Add(core + n);
        // Trimmed digits: "john99" -> "john"
        var noDigits = core.TrimEnd("0123456789".ToCharArray());
        if (noDigits.Length >= 2) Add(noDigits);
        return set.Take(max).ToList();
    }
}
