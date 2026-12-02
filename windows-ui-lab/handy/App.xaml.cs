using System;
using System.Windows;
using System.Windows.Media;

namespace Wozai.UiLab
{
    public partial class ChatApp : Application
    {
        protected override void OnStartup(StartupEventArgs e)
        {
            base.OnStartup(e);
            SetTheme(false);
            new ChatWindow().Show();
        }

        internal static void SetTheme(bool dark)
        {
            var resources = Current.Resources;
            var skin = dark ? "SkinDark" : "SkinDefault";
            resources.MergedDictionaries[0].Source =
                new Uri($"pack://application:,,,/HandyControl;component/Themes/{skin}.xaml");
            Set("Canvas", "#FFFFFF", "#18181B");
            Set("Sidebar", "#F7F7F8", "#202024");
            Set("Surface", "#F1F1F3", "#29292E");
            Set("Line", "#E7E7EB", "#34343A");
            Set("Ink", "#202026", "#F2F1F5");
            Set("Muted", "#63636D", "#B0AFBB");
            Set("Accent", "#6342B3", "#CBB7FF");
            Set("OnAccent", "#FFFFFF", "#281752");
            Set("AccentSoft", "#EFE7FF", "#392B5C");

            void Set(string key, string light, string night)
            {
                var brush = new SolidColorBrush((Color)ColorConverter.ConvertFromString(dark ? night : light));
                brush.Freeze();
                resources["Lab" + key] = brush;
            }
        }
    }
}
