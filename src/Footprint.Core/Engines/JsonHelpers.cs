using System.Text.Json;

namespace Footprint.Core.Engines;

internal static class JsonHelpers
{
    public static string? Str(this JsonElement e, string name) =>
        e.ValueKind == JsonValueKind.Object && e.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.String
            ? v.GetString()
            : null;

    public static int? Int(this JsonElement e, string name)
    {
        if (e.ValueKind != JsonValueKind.Object || !e.TryGetProperty(name, out var v)) return null;
        if (v.ValueKind == JsonValueKind.Number && v.TryGetInt32(out var i)) return i;
        if (v.ValueKind == JsonValueKind.String && int.TryParse(v.GetString(), out i)) return i;
        return null;
    }

    public static bool Bool(this JsonElement e, string name) =>
        e.ValueKind == JsonValueKind.Object && e.TryGetProperty(name, out var v) &&
        (v.ValueKind == JsonValueKind.True || (v.ValueKind == JsonValueKind.String && v.GetString() is "true" or "True"));

    /// <summary>Reads a value that may be a single string/number or an array of them.</summary>
    public static List<string> StrList(this JsonElement e, string name)
    {
        var list = new List<string>();
        if (e.ValueKind != JsonValueKind.Object || !e.TryGetProperty(name, out var v)) return list;
        void Add(JsonElement x)
        {
            if (x.ValueKind == JsonValueKind.String) list.Add(x.GetString()!);
            else if (x.ValueKind == JsonValueKind.Number) list.Add(x.GetRawText());
        }
        if (v.ValueKind == JsonValueKind.Array) foreach (var x in v.EnumerateArray()) Add(x);
        else Add(v);
        return list;
    }

    public static List<int> IntList(this JsonElement e, string name) =>
        e.StrList(name).Select(s => int.TryParse(s, out var i) ? (int?)i : null).OfType<int>().ToList();

    public static Dictionary<string, string>? StrDict(this JsonElement e, string name)
    {
        if (e.ValueKind != JsonValueKind.Object || !e.TryGetProperty(name, out var v) || v.ValueKind != JsonValueKind.Object)
            return null;
        var d = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        foreach (var p in v.EnumerateObject())
            d[p.Name] = p.Value.ValueKind == JsonValueKind.String ? p.Value.GetString()! : p.Value.GetRawText();
        return d;
    }

    /// <summary>Deep-copies JSON replacing <paramref name="token"/> inside every string value.</summary>
    public static string ReplaceInJson(JsonElement e, string token, string value)
    {
        using var ms = new MemoryStream();
        using (var w = new Utf8JsonWriter(ms)) Write(e, w, token, value);
        return System.Text.Encoding.UTF8.GetString(ms.ToArray());
    }

    private static void Write(JsonElement e, Utf8JsonWriter w, string token, string value)
    {
        switch (e.ValueKind)
        {
            case JsonValueKind.Object:
                w.WriteStartObject();
                foreach (var p in e.EnumerateObject()) { w.WritePropertyName(p.Name); Write(p.Value, w, token, value); }
                w.WriteEndObject();
                break;
            case JsonValueKind.Array:
                w.WriteStartArray();
                foreach (var x in e.EnumerateArray()) Write(x, w, token, value);
                w.WriteEndArray();
                break;
            case JsonValueKind.String:
                w.WriteStringValue(e.GetString()!.Replace(token, value));
                break;
            default:
                e.WriteTo(w);
                break;
        }
    }

    public static bool Is2xx(int status) => status is >= 200 and < 300;
}
