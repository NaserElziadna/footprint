using Footprint.Core;

namespace Footprint.App;

/// <summary>Application-wide singletons shared by the view models.</summary>
public sealed class AppServices
{
    public FootprintSettings Settings { get; } = FootprintSettings.Load();
    public EngineRegistry Registry { get; } = new();
    public DataStore Store { get; }
    public HistoryStore History { get; }

    public AppServices()
    {
        Store = new DataStore(Settings);
        History = new HistoryStore(Settings);
    }
}
