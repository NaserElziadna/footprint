using System.Globalization;
using System.Windows;
using System.Windows.Data;
using System.Windows.Media;
using Footprint.Core;

namespace Footprint.App;

/// <summary>Maps a <see cref="CheckStatus"/> to a theme brush. Parameter "bg" selects the background variant.</summary>
public sealed class StatusBrushConverter : IValueConverter
{
    public object Convert(object value, Type targetType, object parameter, CultureInfo culture)
    {
        var background = parameter as string == "bg";
        var (key, fallback) = (value as CheckStatus?) switch
        {
            CheckStatus.Found => background ? ("SystemFillColorSuccessBackgroundBrush", "#1F2B8A3E") : ("SystemFillColorSuccessBrush", "#2B8A3E"),
            CheckStatus.Unknown => background ? ("SystemFillColorCautionBackgroundBrush", "#1FB25E09") : ("SystemFillColorCautionBrush", "#B25E09"),
            CheckStatus.Error => background ? ("SystemFillColorCriticalBackgroundBrush", "#1FC92A2A") : ("SystemFillColorCriticalBrush", "#C92A2A"),
            _ => background ? ("SubtleFillColorSecondaryBrush", "#14808080") : ("TextFillColorSecondaryBrush", "#6B6F76"),
        };
        return Application.Current?.TryFindResource(key) as Brush
               ?? new SolidColorBrush((Color)ColorConverter.ConvertFromString(fallback));
    }

    public object ConvertBack(object value, Type targetType, object parameter, CultureInfo culture) => Binding.DoNothing;
}

/// <summary>True when the bound value equals the parameter (for radio buttons bound to an enum).</summary>
public sealed class EqualsConverter : IValueConverter
{
    public object Convert(object value, Type targetType, object parameter, CultureInfo culture) =>
        string.Equals(value?.ToString(), parameter?.ToString(), StringComparison.Ordinal);

    public object ConvertBack(object value, Type targetType, object parameter, CultureInfo culture) =>
        value is true && parameter is string s ? Enum.Parse(targetType, s) : Binding.DoNothing;
}

/// <summary>Collapsed for null, empty strings, false and zero.</summary>
public sealed class VisibleWhenConverter : IValueConverter
{
    public object Convert(object value, Type targetType, object parameter, CultureInfo culture)
    {
        var visible = value switch
        {
            null => false,
            bool b => b,
            string s => s.Length > 0,
            int i => i != 0,
            _ => true,
        };
        if (parameter as string == "invert") visible = !visible;
        return visible ? Visibility.Visible : Visibility.Collapsed;
    }

    public object ConvertBack(object value, Type targetType, object parameter, CultureInfo culture) => Binding.DoNothing;
}
