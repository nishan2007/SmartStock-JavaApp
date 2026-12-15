using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.IO.Compression;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

internal static class StudioProductProof
{
    private const string ProofOrigin = "https://product-proof.smartstudio.invalid/";
    private const string ProofPage = ProofOrigin + "index.html";
    private const string ResponseHeaders = "Cache-Control: no-store\r\n" +
        "Referrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n" +
        "Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self'; " +
        "connect-src 'self'; img-src data:; frame-ancestors 'none'\r\n";
    private static readonly Dictionary<string, string> ContentTypes = new Dictionary<string, string>
    {
        { "index.html", "text/html" }, { "viewer.css", "text/css" }, { "scene.json", "application/json" },
        { "viewer.js", "text/javascript" }, { "OrbitControls.js", "text/javascript" },
        { "three.module.min.js", "text/javascript" }, { "three.core.min.js", "text/javascript" }
    };

    [STAThread]
    private static int Main(string[] args)
    {
        long ownerHandle;
        int studioPid;
        if (args.Length != 2 || !long.TryParse(args[0], out ownerHandle) ||
            !int.TryParse(args[1], out studioPid))
            return 1;

        var files = new Dictionary<string, byte[]>();
        try
        {
            using (var input = Console.OpenStandardInput())
            using (var archive = new ZipArchive(input, ZipArchiveMode.Read))
                foreach (string file in ContentTypes.Keys)
                    using (var data = archive.GetEntry(file).Open())
                    using (var buffer = new MemoryStream())
                    {
                        data.CopyTo(buffer);
                        files.Add(file, buffer.ToArray());
                    }
        }
        catch (Exception)
        {
            Report("error: Smart Studio could not read the 3D proof data.");
            return 1;
        }

        Application.EnableVisualStyles();
        using (var studio = Process.GetProcessById(studioPid))
        using (var window = new Form())
        using (var viewer = new WebView2())
        using (var monitor = new Timer())
        {
            window.Text = "Smart Studio — 3D Product proof";
            window.Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);
            window.StartPosition = FormStartPosition.CenterScreen;
            window.ClientSize = new Size(990, 740);
            window.MinimumSize = new Size(475, 440);
            window.ShowInTaskbar = ownerHandle == 0;
            viewer.Dock = DockStyle.Fill;
            viewer.CreationProperties = new CoreWebView2CreationProperties
            {
                UserDataFolder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                    "SmartStudio", "ProductProofWebView")
            };
            window.Controls.Add(viewer);
            bool ready = false;
            window.Shown += async delegate
            {
                try
                {
                    await viewer.EnsureCoreWebView2Async();
                    var web = viewer.CoreWebView2;
                    web.Settings.AreDevToolsEnabled = false;
                    web.Settings.AreDefaultContextMenusEnabled = false;
                    web.Settings.AreHostObjectsAllowed = false;
                    web.NavigationStarting += (sender, eventArgs) => { eventArgs.Cancel = eventArgs.Uri != ProofPage; };
                    web.NewWindowRequested += (sender, eventArgs) => { eventArgs.Handled = true; };
                    // Supply the viewer and artwork from memory. No local HTTP listener or external requests.
                    web.AddWebResourceRequestedFilter("*", CoreWebView2WebResourceContext.All,
                        CoreWebView2WebResourceRequestSourceKinds.All);
                    web.WebResourceRequested += (sender, eventArgs) =>
                    {
                        string uri = eventArgs.Request.Uri;
                        byte[] data;
                        if (eventArgs.Request.Method != "GET" || !uri.StartsWith(ProofOrigin, StringComparison.Ordinal) ||
                            !files.TryGetValue(uri.Substring(ProofOrigin.Length), out data))
                        {
                            eventArgs.Response = web.Environment.CreateWebResourceResponse(null, 404, "Not Found", "");
                            return;
                        }
                        string mime = ContentTypes[uri.Substring(ProofOrigin.Length)];
                        eventArgs.Response = web.Environment.CreateWebResourceResponse(new MemoryStream(data, false),
                            200, "OK", "Content-Type: " + mime + "; charset=utf-8\r\n" + ResponseHeaders);
                    };
                    web.NavigationCompleted += (sender, eventArgs) =>
                    {
                        if (eventArgs.IsSuccess || ready) return;
                        Report("error: Smart Studio could not load its 3D preview.");
                        window.Close();
                    };
                    web.WebMessageReceived += (sender, eventArgs) =>
                    {
                        if (ready || eventArgs.Source != ProofPage) return;
                        string message = eventArgs.TryGetWebMessageAsString();
                        if (message == "ready") { ready = true; Report(message); }
                        else if (message == "error")
                        {
                            Report("error: Smart Studio could not render this model. Use Photo proof to check the artwork.");
                            window.Close();
                        }
                    };
                    web.Navigate(ProofPage);
                }
                catch (WebView2RuntimeNotFoundException)
                {
                    Report("error: Install or repair the Microsoft Edge WebView2 Runtime, then reopen Smart Studio.");
                    window.Close();
                }
                catch (Exception)
                {
                    Report("error: Smart Studio could not start its 3D preview window.");
                    window.Close();
                }
            };
            monitor.Interval = 1000;
            monitor.Tick += (sender, eventArgs) => { if (studio.HasExited) window.Close(); };
            monitor.Start();
            if (ownerHandle == 0) window.Show();
            else window.Show(new Owner(new IntPtr(ownerHandle)));
            Application.Run(window);
            return ready ? 0 : 1;
        }
    }

    private static void Report(string message)
    {
        Console.WriteLine(message);
        Console.Out.Flush();
    }

    private sealed class Owner : IWin32Window
    {
        public Owner(IntPtr handle) { Handle = handle; }
        public IntPtr Handle { get; private set; }
    }
}
