using System.Text.Json;

namespace Footprint.Core;

public sealed class FootprintSettings
{
    public double TimeoutSeconds { get; set; } = 12;
    public int Concurrency { get; set; } = 40;
    /// <summary>Re-download site databases when the cached copy is older than this.</summary>
    public double DataMaxAgeHours { get; set; } = 168;
    public string? Proxy { get; set; }
    /// <summary>Re-check every "found" result with a random username and downgrade catch-all sites.</summary>
    public bool VerifyWithControl { get; set; } = true;
    /// <summary>Check at most this many sites per engine, most popular first (0 = no limit).</summary>
    public int MaxSitesPerEngine { get; set; } = 1500;
    public string UserAgent { get; set; } =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0 Safari/537.36";
    public string DataDirectory { get; set; } = DefaultDataDirectory();

    public static string DefaultDataDirectory()
    {
        var env = Environment.GetEnvironmentVariable("FOOTPRINT_DATA_DIR");
        if (!string.IsNullOrWhiteSpace(env)) return env;
        var root = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData, Environment.SpecialFolderOption.Create);
        if (string.IsNullOrEmpty(root)) root = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), ".local", "share");
        return Path.Combine(root, "Footprint");
    }

    private static string SettingsPath(string dir) => Path.Combine(dir, "settings.json");

    public static FootprintSettings Load()
    {
        var path = SettingsPath(DefaultDataDirectory());
        try
        {
            if (File.Exists(path))
                return JsonSerializer.Deserialize<FootprintSettings>(File.ReadAllText(path), Json.Options) ?? new();
        }
        catch (Exception ex) when (ex is IOException or JsonException or UnauthorizedAccessException)
        {
        }
        return new FootprintSettings();
    }

    public void Save()
    {
        Directory.CreateDirectory(DataDirectory);
        File.WriteAllText(SettingsPath(DataDirectory), JsonSerializer.Serialize(this, Json.Options));
    }
}

internal static class Json
{
    public static readonly JsonSerializerOptions Options = new()
    {
        WriteIndented = true,
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        Converters = { new System.Text.Json.Serialization.JsonStringEnumConverter(JsonNamingPolicy.SnakeCaseLower) },
    };
}
