using System.ComponentModel;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Runtime.Versioning;
using System.Windows.Forms;

namespace Rrr.Companion;

[SupportedOSPlatform("windows10.0.17763")]
internal sealed class CompanionWindow : Form
{
    private const string RfcommUuid = "29bfd374-9d37-44da-958b-1d2f9bd5b7ea";

    private static readonly Color BgDark = Color.FromArgb(11, 15, 23);         // #0B0F17
    private static readonly Color CardBg = Color.FromArgb(19, 26, 38);         // #131A26
    private static readonly Color CardBorder = Color.FromArgb(36, 48, 68);     // #243044
    private static readonly Color AccentCyan = Color.FromArgb(56, 189, 248);   // #38BDF8
    private static readonly Color AccentGreen = Color.FromArgb(34, 197, 94);   // #22C55E
    private static readonly Color AccentAmber = Color.FromArgb(245, 158, 11);  // #F59E0B
    private static readonly Color TextPrimary = Color.FromArgb(241, 245, 249);
    private static readonly Color TextSecondary = Color.FromArgb(148, 163, 184);
    private static readonly Color PillMuted = Color.FromArgb(100, 116, 139);
    private static readonly Color LogBg = Color.FromArgb(8, 11, 17);

    private readonly PairingCodeManager _pairingCodes;
    private readonly System.Windows.Forms.Timer _refreshTimer = new() { Interval = 250 };
    private readonly NotifyIcon _notifyIcon;
    private readonly ContextMenuStrip _trayMenu;

    // ── En-tête ──────────────────────────────────────────────────────────────
    private readonly StatusPill _headerStatusPill = new();
    private readonly Label _headerNoticeLabel = new();

    // ── Carte centrale ───────────────────────────────────────────────────────
    private readonly RoundedCardPanel _centralCard;
    private readonly Panel _idleView = new();
    private readonly Panel _listeningView = new();
    private readonly Panel _connectedView = new();

    // Idle
    private readonly Label _idleWarningLabel = new();
    private readonly RoundedButton _enablePairingButton = new();

    // Listening
    private readonly Label _listeningHintLabel = new();
    private readonly Label _codeLabel = new();
    private readonly Label _countdownLabel = new();
    private readonly RoundedButton _copyButton = new();
    private readonly RoundedButton _cancelListeningButton = new();

    // Connected
    private readonly Label _connectedTitleLabel = new();
    private readonly Label _connectedModeLabel = new();
    private readonly Label _connectedMicLabel = new();
    private readonly CheckBox _gameBarCheckBox = new();
    private readonly RoundedButton _disconnectButton = new();
    private readonly RoundedButton _forgetButton = new();

    // ── Indicateurs Wi-Fi / USB / Bluetooth ──────────────────────────────────
    private readonly ConnectionPillCard _wifiPill = new("Wi-Fi");
    private readonly ConnectionPillCard _usbPill = new("USB");
    private readonly ConnectionPillCard _bluetoothPill = new("Bluetooth");

    // ── Détails techniques (repliés par défaut) ──────────────────────────────
    private readonly TableLayoutPanel _rootLayout;
    private readonly LinkLabel _detailsToggle = new();
    private readonly RoundedCardPanel _detailsPanel;
    private readonly Label _techSummaryLabel = new();
    private readonly ListBox _journal = new();

    private Func<Task>? _disconnectAction;
    private Func<byte[], Task>? _forgetDeviceAction;
    private Func<GamepadDiagnostics>? _gamepadDiagnosticsProvider;
    private Func<MicAudioStatus>? _micStatusProvider;
    private Func<GameAudioLoopbackStatus>? _gameAudioStatusProvider;
    private Action<bool>? _gameBarOptionChanged;
    private string _lastTechSummary = string.Empty;
    private long _lastTechSummaryTick;

    private bool _listeningRequested;
    private bool _detailsExpanded;
    private bool _wifiAvailable = true;
    private bool _usbAvailable;
    private bool _udpServerListening;
    private bool _bluetoothAvailable;
    private bool _firewallBlocked;
    private string? _noticeMessage;
    private readonly Panel _elevationBanner = new();
    private bool _elevationWarningVisible;
    private string _firewallSummary = $"Port UDP d'écoute : 0.0.0.0:{NetworkEnvironment.UdpPort}";
    private string _rfcommStatus = "démarrage du serveur Bluetooth…";
    private DeviceConnectionInfo? _connectedDevice;
    private string? _lastCode;
    private bool _closed;
    private bool _exiting;

    public CompanionWindow(PairingCodeManager pairingCodes, Action onClosed)
    {
        _pairingCodes = pairingCodes;

        Text = "RRR Compagnon";
        Size = new Size(720, 520);
        MinimumSize = new Size(640, 460);
        StartPosition = FormStartPosition.CenterScreen;
        BackColor = BgDark;
        ForeColor = TextPrimary;
        Font = new Font("Segoe UI", 10F);
        DoubleBuffered = true;
        AutoScaleMode = AutoScaleMode.Dpi;

        // ── Grille principale extensible (4 blocs, marges 24 px, espace 16 px) ──
        _rootLayout = new TableLayoutPanel
        {
            Dock = DockStyle.Fill,
            BackColor = BgDark,
            Padding = new Padding(24),
            ColumnCount = 1,
            RowCount = 5,
            AutoScroll = false,
        };
        _rootLayout.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100F));
        _rootLayout.RowStyles.Add(new RowStyle(SizeType.AutoSize));      // 0: En-tête
        _rootLayout.RowStyles.Add(new RowStyle(SizeType.Percent, 100F)); // 1: Carte centrale
        _rootLayout.RowStyles.Add(new RowStyle(SizeType.AutoSize));      // 2: 3 indicateurs
        _rootLayout.RowStyles.Add(new RowStyle(SizeType.AutoSize));      // 3: Lien Détails techniques
        _rootLayout.RowStyles.Add(new RowStyle(SizeType.Absolute, 0F));  // 4: Zone détails (repliée)

        // ── Bloc 1 : En-tête ────────────────────────────────────────────────
        TableLayoutPanel headerPanel = new()
        {
            Dock = DockStyle.Top,
            AutoSize = true,
            BackColor = BgDark,
            ColumnCount = 2,
            RowCount = 2,
            Margin = new Padding(0, 0, 0, 16),
        };
        headerPanel.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100F));
        headerPanel.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        headerPanel.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        headerPanel.RowStyles.Add(new RowStyle(SizeType.AutoSize));

        Label titleLabel = new()
        {
            Text = "RRR Compagnon",
            AutoSize = true,
            ForeColor = TextPrimary,
            Font = new Font("Segoe UI", 18F, FontStyle.Bold),
            Anchor = AnchorStyles.Left,
            Margin = new Padding(0),
        };

        _headerStatusPill.Anchor = AnchorStyles.Right;
        _headerStatusPill.Margin = new Padding(12, 0, 0, 0);
        _headerStatusPill.SetState("Prêt", AccentCyan);

        _headerNoticeLabel.AutoSize = true;
        _headerNoticeLabel.ForeColor = AccentCyan;
        _headerNoticeLabel.Font = new Font("Segoe UI", 9.5F);
        _headerNoticeLabel.TextAlign = ContentAlignment.MiddleLeft;
        _headerNoticeLabel.Anchor = AnchorStyles.Left;
        _headerNoticeLabel.Margin = new Padding(0, 10, 0, 0);
        _headerNoticeLabel.Visible = false;

        headerPanel.Controls.Add(titleLabel, 0, 0);
        headerPanel.Controls.Add(_headerStatusPill, 1, 0);
        headerPanel.Controls.Add(_headerNoticeLabel, 0, 1);
        headerPanel.SetColumnSpan(_headerNoticeLabel, 2);

        // ── Bloc 2 : Carte centrale d'action ────────────────────────────────
        _centralCard = new RoundedCardPanel
        {
            Dock = DockStyle.Fill,
            CardBackColor = CardBg,
            BorderColor = CardBorder,
            CornerRadius = 12,
            Padding = new Padding(28, 24, 28, 24),
            Margin = new Padding(0, 0, 0, 16),
        };

        BuildIdleView();
        BuildListeningView();
        BuildConnectedView();

        _centralCard.Controls.Add(_idleView);
        _centralCard.Controls.Add(_listeningView);
        _centralCard.Controls.Add(_connectedView);

        // ── Bloc 3 : 3 indicateurs (Wi-Fi, USB, Bluetooth) ──────────────────
        TableLayoutPanel pillsRow = new()
        {
            Dock = DockStyle.Top,
            AutoSize = true,
            BackColor = BgDark,
            ColumnCount = 3,
            RowCount = 1,
            Margin = new Padding(0, 0, 0, 16),
        };
        pillsRow.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 33.33F));
        pillsRow.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 33.34F));
        pillsRow.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 33.33F));
        pillsRow.RowStyles.Add(new RowStyle(SizeType.AutoSize));

        _wifiPill.Margin = new Padding(0, 0, 4, 0);
        _usbPill.Margin = new Padding(4, 0, 4, 0);
        _bluetoothPill.Margin = new Padding(4, 0, 0, 0);

        pillsRow.Controls.Add(_wifiPill, 0, 0);
        pillsRow.Controls.Add(_usbPill, 1, 0);
        pillsRow.Controls.Add(_bluetoothPill, 2, 0);

        // ── Bloc 4 : Lien discret « Détails techniques » (replié) ───────────
        _detailsToggle.Text = "▸ Détails techniques";
        _detailsToggle.AutoSize = true;
        _detailsToggle.LinkColor = TextSecondary;
        _detailsToggle.ActiveLinkColor = AccentCyan;
        _detailsToggle.VisitedLinkColor = TextSecondary;
        _detailsToggle.LinkBehavior = LinkBehavior.HoverUnderline;
        _detailsToggle.Font = new Font("Segoe UI", 9.5F);
        _detailsToggle.Margin = new Padding(0, 0, 0, 0);
        _detailsToggle.Anchor = AnchorStyles.Left;
        _detailsToggle.LinkClicked += (_, _) => ToggleTechnicalDetails();

        _detailsPanel = new RoundedCardPanel
        {
            Dock = DockStyle.Fill,
            CardBackColor = CardBg,
            BorderColor = CardBorder,
            CornerRadius = 12,
            Padding = new Padding(14),
            Margin = new Padding(0, 10, 0, 0),
            Visible = false,
        };

        TableLayoutPanel detailsLayout = new()
        {
            Dock = DockStyle.Fill,
            BackColor = CardBg,
            ColumnCount = 1,
            RowCount = 2,
        };
        detailsLayout.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100F));
        detailsLayout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        detailsLayout.RowStyles.Add(new RowStyle(SizeType.Percent, 100F));

        _techSummaryLabel.AutoSize = true;
        _techSummaryLabel.ForeColor = TextSecondary;
        _techSummaryLabel.Font = new Font("Consolas", 8.5F);
        _techSummaryLabel.Margin = new Padding(0, 0, 0, 8);
        _techSummaryLabel.Text = BuildTechnicalSummary();

        _journal.Dock = DockStyle.Fill;
        _journal.BorderStyle = BorderStyle.FixedSingle;
        _journal.BackColor = LogBg;
        _journal.ForeColor = Color.FromArgb(203, 213, 225);
        _journal.Font = new Font("Consolas", 8.5F);
        _journal.IntegralHeight = false;
        _journal.HorizontalScrollbar = true;

        detailsLayout.Controls.Add(_techSummaryLabel, 0, 0);
        detailsLayout.Controls.Add(_journal, 0, 1);
        _detailsPanel.Controls.Add(detailsLayout);

        _rootLayout.Controls.Add(headerPanel, 0, 0);
        _rootLayout.Controls.Add(_centralCard, 0, 1);
        _rootLayout.Controls.Add(pillsRow, 0, 2);
        _rootLayout.Controls.Add(_detailsToggle, 0, 3);
        _rootLayout.Controls.Add(_detailsPanel, 0, 4);

        Controls.Add(_rootLayout);

        // ── Zone de notification (tray) ─────────────────────────────────────
        _trayMenu = new ContextMenuStrip();
        _trayMenu.Items.Add("Afficher", null, (_, _) => ShowFromTray());
        _trayMenu.Items.Add("Quitter", null, (_, _) => ForceClose());

        _notifyIcon = new NotifyIcon
        {
            Icon = SystemIcons.Application,
            Text = "RRR Compagnon",
            ContextMenuStrip = _trayMenu,
            Visible = true,
        };
        BuildElevationBanner();
        _notifyIcon.DoubleClick += (_, _) => ShowFromTray();

        _pairingCodes.PairingSucceeded += OnPairingSucceeded;
        _pairingCodes.CodeGenerated += OnCodeGenerated;
        _refreshTimer.Tick += (_, _) => RefreshState();
        _refreshTimer.Start();

        FormClosing += (_, args) =>
        {
            if (_exiting || args.CloseReason != CloseReason.UserClosing)
            {
                return;
            }

            args.Cancel = true;
            Hide();
            _notifyIcon.ShowBalloonTip(
                2000,
                "RRR Compagnon",
                "Le compagnon reste actif en arrière-plan.",
                ToolTipIcon.Info);
        };

        FormClosed += (_, _) =>
        {
            _closed = true;
            _refreshTimer.Stop();
            _refreshTimer.Dispose();
            _pairingCodes.PairingSucceeded -= OnPairingSucceeded;
            _pairingCodes.CodeGenerated -= OnCodeGenerated;
            _notifyIcon.Visible = false;
            _notifyIcon.Dispose();
            _trayMenu.Dispose();
            onClosed();
        };

        RefreshState();
        ReportStatus($"Démarrage de RRR Compagnon (UDP 0.0.0.0:{NetworkEnvironment.UdpPort})…");
    }

    public void ConfigureActions(Func<Task> disconnectAction, Func<byte[], Task> forgetDeviceAction)
    {
        _disconnectAction = disconnectAction;
        _forgetDeviceAction = forgetDeviceAction;
    }

    public void ConfigureDiagnostics(
        Func<GamepadDiagnostics> gamepadDiagnosticsProvider,
        Func<MicAudioStatus> micStatusProvider,
        Func<GameAudioLoopbackStatus>? gameAudioStatusProvider = null,
        Action<bool>? gameBarOptionChanged = null,
        bool gameBarEnabledByDefault = true)
    {
        _gamepadDiagnosticsProvider = gamepadDiagnosticsProvider;
        _micStatusProvider = micStatusProvider;
        _gameAudioStatusProvider = gameAudioStatusProvider;
        _gameBarOptionChanged = gameBarOptionChanged;
        RunOnUi(() =>
        {
            _gameBarCheckBox.Checked = gameBarEnabledByDefault;
            UpdateTechnicalSummary();
        });
    }

    public void UpdateTransportAvailability(TransportAvailability availability)
    {
        RunOnUi(() =>
        {
            _wifiAvailable = availability.WifiAvailable;
            _usbAvailable = availability.UsbAvailable;
            // Le serveur UDP 45800 écoute déjà sur 0.0.0.0 : le partage USB est prêt immédiatement.
            _udpServerListening = true;
            _bluetoothAvailable = availability.BluetoothAvailable;
            RefreshTransportPills();
        });
    }

    /// <summary>
    /// Publie l'état du serveur RFCOMM (écoute automatique dès le lancement, arrêt, motif) pour
    /// l'afficher dans « Détails techniques ».
    /// </summary>
    public void UpdateRfcommStatus(string status)
    {
        RunOnUi(() =>
        {
            _rfcommStatus = status;
            UpdateTechnicalSummary();
        });
    }

    public void UpdateFirewallStatus(FirewallCheckResult result)
    {
        RunOnUi(() =>
        {
            _firewallBlocked = result.IsLikelyBlocked;
            _firewallSummary = result.Summary;
            _techSummaryLabel.Text = BuildTechnicalSummary();
            RefreshState();
            ReportStatus(result.Summary);
        });
    }

    public void ShowNotice(string message)
    {
        RunOnUi(() =>
        {
            _noticeMessage = message;
            _headerNoticeLabel.Text = message;
            _headerNoticeLabel.Visible = true;
            ApplyIdleBanner();
        });
    }

    public void ClearNotice()
    {
        RunOnUi(() =>
        {
            _noticeMessage = null;
            _headerNoticeLabel.Text = string.Empty;
            _headerNoticeLabel.Visible = false;
            ApplyIdleBanner();
        });
    }

    /// <summary>
    /// §10.5 : affiche le bandeau d'élévation lorsqu'une fenêtre administrateur bloque SendInput.
    /// Ne s'élève jamais automatiquement.
    /// </summary>
    public void SetElevationWarning(bool visible)
    {
        RunOnUi(() =>
        {
            if (_elevationWarningVisible == visible)
            {
                return;
            }

            _elevationWarningVisible = visible;
            _elevationBanner.Visible = visible;
        });
    }

    private void BuildElevationBanner()
    {
        _elevationBanner.Dock = DockStyle.Top;
        _elevationBanner.Height = 42;
        _elevationBanner.BackColor = Color.FromArgb(62, 42, 12);
        _elevationBanner.Visible = false;

        Label warningLabel = new()
        {
            Text = "Fenêtre administrateur active : Windows bloque le clavier et la souris injectés.",
            ForeColor = AccentAmber,
            Font = new Font("Segoe UI", 9.5F, FontStyle.Bold),
            AutoSize = false,
            Dock = DockStyle.Fill,
            TextAlign = ContentAlignment.MiddleLeft,
            Padding = new Padding(12, 0, 8, 0),
        };

        Button relaunchButton = new()
        {
            Text = "Relancer en administrateur",
            AutoSize = true,
            Dock = DockStyle.Right,
            FlatStyle = FlatStyle.Flat,
            BackColor = AccentAmber,
            ForeColor = Color.FromArgb(24, 18, 8),
            Font = new Font("Segoe UI", 9F, FontStyle.Bold),
            Margin = new Padding(6),
            Padding = new Padding(10, 4, 10, 4),
            Cursor = Cursors.Hand,
        };
        relaunchButton.FlatAppearance.BorderSize = 0;
        relaunchButton.Click += (_, _) => RelaunchAsAdministrator();

        _elevationBanner.Controls.Add(warningLabel);
        _elevationBanner.Controls.Add(relaunchButton);
        Controls.Add(_elevationBanner);
        _elevationBanner.BringToFront();
    }

    private void RelaunchAsAdministrator()
    {
        try
        {
            string? exePath = Environment.ProcessPath;
            if (string.IsNullOrEmpty(exePath))
            {
                return;
            }

            Process.Start(new ProcessStartInfo
            {
                FileName = exePath,
                UseShellExecute = true,
                Verb = "runas",
            });
            _exiting = true;
            Close();
        }
        catch (Exception exception)
        {
            ReportStatus($"Élévation annulée : {exception.Message}");
        }
    }

    private void ApplyIdleBanner()
    {
        if (!string.IsNullOrWhiteSpace(_noticeMessage))
        {
            _idleWarningLabel.Text = _noticeMessage;
            _idleWarningLabel.ForeColor = AccentCyan;
            _idleWarningLabel.Visible = true;
            return;
        }

        _idleWarningLabel.Text = "Le pare-feu Windows semble bloquer les connexions entrantes. Consultez « Détails techniques ».";
        _idleWarningLabel.ForeColor = AccentAmber;
        _idleWarningLabel.Visible = _firewallBlocked;
    }

    public void NotifyPairingRequested(string requesterDescription)
    {
        RunOnUi(() =>
        {
            _listeningRequested = true;
            _connectedDevice = null;
            ShowFromTray();
            RefreshState();
            _listeningHintLabel.Text = $"Demande reçue de {requesterDescription}. Saisissez ce code dans l'application RRR :";
        });
    }

    public void SetDeviceConnected(DeviceConnectionInfo info)
    {
        RunOnUi(() =>
        {
            _connectedDevice = info;
            _listeningRequested = false;
            _lastCode = null;
            RefreshState();
        });
    }

    public void SetDeviceConnected(string message)
    {
        ReportStatus(message);
    }

    public void SetDeviceDisconnected()
    {
        RunOnUi(() =>
        {
            if (_connectedDevice is null)
            {
                return;
            }

            _connectedDevice = null;
            RefreshState();
            ReportStatus("Téléphone déconnecté.");
        });
    }

    public void ReportStatus(string message)
    {
        if (_closed || IsDisposed)
        {
            return;
        }

        string line = $"[{DateTime.Now:HH:mm:ss}] {message}";
        RunOnUi(() =>
        {
            _journal.Items.Add(line);
            if (_journal.Items.Count > 250)
            {
                _journal.Items.RemoveAt(0);
            }

            _journal.TopIndex = Math.Max(0, _journal.Items.Count - 1);
        });
    }

    public void ForceClose()
    {
        _exiting = true;
        RunOnUi(Close);
    }

    private void BuildIdleView()
    {
        _idleView.Dock = DockStyle.Fill;
        _idleView.BackColor = CardBg;

        TableLayoutPanel layout = new()
        {
            Dock = DockStyle.Fill,
            BackColor = CardBg,
            ColumnCount = 1,
            RowCount = 5,
        };
        layout.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100F));
        layout.RowStyles.Add(new RowStyle(SizeType.Percent, 50F));
        layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        layout.RowStyles.Add(new RowStyle(SizeType.Percent, 50F));

        Label instruction = new()
        {
            Text = "Cliquez sur Activer l'appairage, puis choisissez ce PC dans l'application RRR sur votre téléphone.",
            ForeColor = TextPrimary,
            Font = new Font("Segoe UI", 12F),
            TextAlign = ContentAlignment.MiddleCenter,
            AutoSize = true,
            MaximumSize = new Size(560, 0),
            Anchor = AnchorStyles.None,
            Margin = new Padding(0, 0, 0, 20),
        };

        _enablePairingButton.Text = "Activer l'appairage";
        _enablePairingButton.IsPrimary = true;
        _enablePairingButton.AccentColor = AccentCyan;
        _enablePairingButton.Anchor = AnchorStyles.None;
        _enablePairingButton.Margin = new Padding(0, 0, 0, 0);
        _enablePairingButton.Click += (_, _) => StartPairingMode();

        _idleWarningLabel.Text = "Le pare-feu Windows semble bloquer les connexions entrantes. Consultez « Détails techniques ».";
        _idleWarningLabel.ForeColor = AccentAmber;
        _idleWarningLabel.Font = new Font("Segoe UI", 9.5F);
        _idleWarningLabel.TextAlign = ContentAlignment.MiddleCenter;
        _idleWarningLabel.AutoSize = true;
        _idleWarningLabel.MaximumSize = new Size(560, 0);
        _idleWarningLabel.Anchor = AnchorStyles.None;
        _idleWarningLabel.Margin = new Padding(0, 14, 0, 0);
        _idleWarningLabel.MaximumSize = new Size(560, 0);
        _idleWarningLabel.Visible = false;

        layout.Controls.Add(instruction, 0, 1);
        layout.Controls.Add(_enablePairingButton, 0, 2);
        layout.Controls.Add(_idleWarningLabel, 0, 3);
        _idleView.Controls.Add(layout);
    }

    private void BuildListeningView()
    {
        _listeningView.Dock = DockStyle.Fill;
        _listeningView.BackColor = CardBg;
        _listeningView.Visible = false;

        TableLayoutPanel layout = new()
        {
            Dock = DockStyle.Fill,
            BackColor = CardBg,
            ColumnCount = 1,
            RowCount = 6,
        };
        layout.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100F));
        layout.RowStyles.Add(new RowStyle(SizeType.Percent, 50F));
        layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        layout.RowStyles.Add(new RowStyle(SizeType.Percent, 50F));

        _listeningHintLabel.Text = "Écoute active en Wi-Fi, USB et Bluetooth. Saisissez ce code dans l'application RRR :";
        _listeningHintLabel.ForeColor = TextSecondary;
        _listeningHintLabel.Font = new Font("Segoe UI", 11F);
        _listeningHintLabel.TextAlign = ContentAlignment.MiddleCenter;
        _listeningHintLabel.AutoSize = true;
        _listeningHintLabel.MaximumSize = new Size(580, 0);
        _listeningHintLabel.Anchor = AnchorStyles.None;
        _listeningHintLabel.Margin = new Padding(0, 0, 0, 10);

        _codeLabel.Text = "— — —   — — —";
        _codeLabel.ForeColor = TextPrimary;
        _codeLabel.Font = new Font("Consolas", 36F, FontStyle.Bold, GraphicsUnit.Pixel);
        _codeLabel.TextAlign = ContentAlignment.MiddleCenter;
        _codeLabel.AutoSize = true;
        _codeLabel.Anchor = AnchorStyles.None;
        _codeLabel.Margin = new Padding(0, 4, 0, 4);

        _countdownLabel.Text = string.Empty;
        _countdownLabel.ForeColor = TextSecondary;
        _countdownLabel.Font = new Font("Segoe UI", 9.5F);
        _countdownLabel.TextAlign = ContentAlignment.MiddleCenter;
        _countdownLabel.AutoSize = true;
        _countdownLabel.Anchor = AnchorStyles.None;
        _countdownLabel.Margin = new Padding(0, 0, 0, 16);

        FlowLayoutPanel actions = new()
        {
            AutoSize = true,
            WrapContents = true,
            FlowDirection = FlowDirection.LeftToRight,
            BackColor = CardBg,
            Anchor = AnchorStyles.None,
            Margin = new Padding(0),
        };

        _copyButton.Text = "Copier le code";
        _copyButton.IsPrimary = true;
        _copyButton.AccentColor = AccentCyan;
        _copyButton.Margin = new Padding(0, 0, 12, 0);
        _copyButton.Click += (_, _) => CopyActiveCode();

        _cancelListeningButton.Text = "Annuler";
        _cancelListeningButton.IsPrimary = false;
        _cancelListeningButton.AccentColor = CardBorder;
        _cancelListeningButton.Margin = new Padding(0);
        _cancelListeningButton.Click += (_, _) => CancelListening();

        actions.Controls.Add(_copyButton);
        actions.Controls.Add(_cancelListeningButton);

        layout.Controls.Add(_listeningHintLabel, 0, 1);
        layout.Controls.Add(_codeLabel, 0, 2);
        layout.Controls.Add(_countdownLabel, 0, 3);
        layout.Controls.Add(actions, 0, 4);
        _listeningView.Controls.Add(layout);
    }

    private void BuildConnectedView()
    {
        _connectedView.Dock = DockStyle.Fill;
        _connectedView.BackColor = CardBg;
        _connectedView.Visible = false;

        TableLayoutPanel layout = new()
        {
            Dock = DockStyle.Fill,
            BackColor = CardBg,
            ColumnCount = 1,
            RowCount = 7,
        };
        layout.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100F));
        layout.RowStyles.Add(new RowStyle(SizeType.Percent, 50F));
        layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        layout.RowStyles.Add(new RowStyle(SizeType.Percent, 50F));

        _connectedTitleLabel.Text = "Téléphone connecté";
        _connectedTitleLabel.ForeColor = AccentGreen;
        _connectedTitleLabel.Font = new Font("Segoe UI", 16F, FontStyle.Bold);
        _connectedTitleLabel.TextAlign = ContentAlignment.MiddleCenter;
        _connectedTitleLabel.AutoSize = true;
        _connectedTitleLabel.Anchor = AnchorStyles.None;
        _connectedTitleLabel.Margin = new Padding(0, 0, 0, 6);

        _connectedModeLabel.Text = "Mode actif : Wi-Fi";
        _connectedModeLabel.ForeColor = TextPrimary;
        _connectedModeLabel.Font = new Font("Segoe UI", 11F);
        _connectedModeLabel.TextAlign = ContentAlignment.MiddleCenter;
        _connectedModeLabel.AutoSize = true;
        _connectedModeLabel.Anchor = AnchorStyles.None;
        _connectedModeLabel.Margin = new Padding(0, 0, 0, 6);

        Label savedLabel = new()
        {
            Text = "Appareil enregistré : aucun code ne sera redemandé à la prochaine connexion.",
            ForeColor = TextSecondary,
            Font = new Font("Segoe UI", 9.5F),
            TextAlign = ContentAlignment.MiddleCenter,
            AutoSize = true,
            MaximumSize = new Size(560, 0),
            Anchor = AnchorStyles.None,
            Margin = new Padding(0, 0, 0, 8),
        };

        _connectedMicLabel.Text = string.Empty;
        _connectedMicLabel.ForeColor = AccentAmber;
        _connectedMicLabel.Font = new Font("Segoe UI", 9F);
        _connectedMicLabel.TextAlign = ContentAlignment.MiddleCenter;
        _connectedMicLabel.AutoSize = true;
        _connectedMicLabel.MaximumSize = new Size(560, 0);
        _connectedMicLabel.Anchor = AnchorStyles.None;
        _connectedMicLabel.Margin = new Padding(0, 0, 0, 8);
        _connectedMicLabel.Visible = false;

        _gameBarCheckBox.Text = "Ouvrir la Xbox Game Bar avec le bouton Xbox / PS (Win + G)";
        _gameBarCheckBox.AutoSize = true;
        _gameBarCheckBox.Checked = true;
        _gameBarCheckBox.ForeColor = TextSecondary;
        _gameBarCheckBox.BackColor = CardBg;
        _gameBarCheckBox.Font = new Font("Segoe UI", 9F);
        _gameBarCheckBox.Anchor = AnchorStyles.None;
        _gameBarCheckBox.Margin = new Padding(0, 0, 0, 12);
        _gameBarCheckBox.CheckedChanged += (_, _) => _gameBarOptionChanged?.Invoke(_gameBarCheckBox.Checked);

        FlowLayoutPanel actions = new()
        {
            AutoSize = true,
            WrapContents = true,
            FlowDirection = FlowDirection.LeftToRight,
            BackColor = CardBg,
            Anchor = AnchorStyles.None,
            Margin = new Padding(0),
        };

        _disconnectButton.Text = "Déconnecter";
        _disconnectButton.IsPrimary = true;
        _disconnectButton.AccentColor = AccentCyan;
        _disconnectButton.Margin = new Padding(0, 0, 12, 0);
        _disconnectButton.Click += async (_, _) => await DisconnectCurrentAsync();

        _forgetButton.Text = "Oublier cet appareil";
        _forgetButton.IsPrimary = false;
        _forgetButton.AccentColor = CardBorder;
        _forgetButton.Margin = new Padding(0);
        _forgetButton.Click += async (_, _) => await ForgetCurrentDeviceAsync();

        actions.Controls.Add(_disconnectButton);
        actions.Controls.Add(_forgetButton);

        layout.Controls.Add(_connectedTitleLabel, 0, 1);
        layout.Controls.Add(_connectedModeLabel, 0, 2);
        layout.Controls.Add(savedLabel, 0, 3);
        layout.Controls.Add(_connectedMicLabel, 0, 4);
        layout.Controls.Add(_gameBarCheckBox, 0, 5);
        layout.Controls.Add(actions, 0, 6);
        _connectedView.Controls.Add(layout);
    }

    private void StartPairingMode()
    {
        _listeningRequested = true;
        _connectedDevice = null;
        _pairingCodes.GetActiveCode();
        _listeningHintLabel.Text = "Écoute active en Wi-Fi, USB et Bluetooth. Saisissez ce code dans l'application RRR :";
        RefreshState();
        ReportStatus("Mode appairage activé (Wi-Fi, USB, Bluetooth).");
    }

    private void CancelListening()
    {
        _listeningRequested = false;
        _lastCode = null;
        _pairingCodes.Cancel();
        RefreshState();
        ReportStatus("Appairage annulé.");
    }

    private async Task DisconnectCurrentAsync()
    {
        if (_disconnectAction is not null)
        {
            await _disconnectAction();
        }

        _connectedDevice = null;
        RefreshState();
    }

    private async Task ForgetCurrentDeviceAsync()
    {
        DeviceConnectionInfo? info = _connectedDevice;
        if (info is null)
        {
            return;
        }

        DialogResult confirm = MessageBox.Show(
            this,
            $"Oublier « {info.DeviceName} » ?\nUn nouveau code à 6 chiffres sera demandé à la prochaine connexion.",
            "RRR Compagnon",
            MessageBoxButtons.YesNo,
            MessageBoxIcon.Question);
        if (confirm != DialogResult.Yes)
        {
            return;
        }

        if (_forgetDeviceAction is not null)
        {
            await _forgetDeviceAction(info.PairingId);
        }

        _connectedDevice = null;
        RefreshState();
    }

    private void ToggleTechnicalDetails()
    {
        _detailsExpanded = !_detailsExpanded;
        _detailsToggle.Text = _detailsExpanded ? "▾ Détails techniques" : "▸ Détails techniques";
        _detailsPanel.Visible = _detailsExpanded;

        if (_detailsExpanded)
        {
            _rootLayout.RowStyles[4] = new RowStyle(SizeType.Absolute, 196F);
            if (Height < 680)
            {
                Height = 680;
            }
            UpdateTechnicalSummary();
        }
        else
        {
            _rootLayout.RowStyles[4] = new RowStyle(SizeType.Absolute, 0F);
            if (Height > 560)
            {
                Height = 520;
            }
        }
    }

    private void RefreshState()
    {
        if (_closed || IsDisposed || !IsHandleCreated)
        {
            return;
        }

        RefreshTransportPills();
        if (_detailsExpanded && Environment.TickCount64 - _lastTechSummaryTick >= 500)
        {
            _lastTechSummaryTick = Environment.TickCount64;
            UpdateTechnicalSummary();
        }

        if (_connectedDevice is { } device)
        {
            _idleView.Visible = false;
            _listeningView.Visible = false;
            _connectedView.Visible = true;

            _headerStatusPill.SetState($"Connecté à {device.DeviceName}", AccentGreen);
            _connectedTitleLabel.Text = device.DeviceName;
            _connectedModeLabel.Text = $"Mode actif : {device.TransportMode}";
            if (_micStatusProvider is not null)
            {
                MicAudioStatus mic = _micStatusProvider();
                _connectedMicLabel.Text = mic.UserMessage;
                _connectedMicLabel.ForeColor = mic.VirtualCableDetected ? AccentGreen : AccentAmber;
                _connectedMicLabel.Visible = true;
            }
            else
            {
                _connectedMicLabel.Visible = false;
            }
            return;
        }

        bool hasActiveCode = _pairingCodes.TryGetActiveCode(out string code, out TimeSpan remaining);
        if (_listeningRequested || hasActiveCode)
        {
            _listeningRequested = true;
            _idleView.Visible = false;
            _connectedView.Visible = false;
            _listeningView.Visible = true;

            _headerStatusPill.SetState("En écoute…", AccentCyan);
            if (hasActiveCode)
            {
                _lastCode = code;
                _codeLabel.Text = FormatSpacedCode(code);
                _codeLabel.ForeColor = TextPrimary;
                _copyButton.Enabled = true;
                int seconds = Math.Max(1, (int)Math.Ceiling(remaining.TotalSeconds));
                _countdownLabel.Text = $"Valable encore {seconds} s";
            }
            else if (_lastCode is not null)
            {
                _lastCode = null;
                _listeningRequested = false;
                _idleView.Visible = true;
                _listeningView.Visible = false;
                _headerStatusPill.SetState("Prêt", AccentCyan);
                ApplyIdleBanner();
            }
            else
            {
                _codeLabel.Text = "— — —   — — —";
                _codeLabel.ForeColor = TextSecondary;
                _copyButton.Enabled = false;
                _countdownLabel.Text = "En attente du téléphone…";
            }

            return;
        }

        _idleView.Visible = true;
        _listeningView.Visible = false;
        _connectedView.Visible = false;
        ApplyIdleBanner();
        _headerStatusPill.SetState("Prêt", AccentCyan);
    }

    private void RefreshTransportPills()
    {
        string? activeMode = _connectedDevice?.TransportMode;

        (string wifiText, Color wifiColor) = activeMode == "Wi-Fi"
            ? ("Actif", AccentGreen)
            : _wifiAvailable
                ? ("Prêt", AccentCyan)
                : ("Indisponible", PillMuted);

        (string usbText, Color usbColor) = activeMode == "USB"
            ? ("Actif", AccentGreen)
            : (_usbAvailable || _udpServerListening)
                ? ("Prêt", AccentCyan)
                : ("Indisponible", PillMuted);

        (string btText, Color btColor) = activeMode == "Bluetooth"
            ? ("Actif", AccentGreen)
            : _bluetoothAvailable
                ? ("Prêt", AccentCyan)
                : ("Indisponible", PillMuted);

        _wifiPill.SetState(wifiText, wifiColor);
        _usbPill.SetState(usbText, usbColor);
        _bluetoothPill.SetState(btText, btColor);
    }

    private void CopyActiveCode()
    {
        if (_pairingCodes.TryGetActiveCode(out string code, out _))
        {
            Clipboard.SetText(code);
            _copyButton.Text = "Code copié ✓";
            ReportStatus("Code d'appairage copié dans le presse-papiers.");
            System.Windows.Forms.Timer resetTimer = new() { Interval = 1500 };
            resetTimer.Tick += (_, _) =>
            {
                resetTimer.Stop();
                resetTimer.Dispose();
                if (!_closed && !IsDisposed)
                {
                    _copyButton.Text = "Copier le code";
                }
            };
            resetTimer.Start();
        }
    }

    private void OnCodeGenerated(string _)
    {
        RunOnUi(() =>
        {
            _listeningRequested = true;
            RefreshState();
        });
    }

    private void OnPairingSucceeded()
    {
        RunOnUi(() =>
        {
            _lastCode = null;
            _listeningRequested = false;
            RefreshState();
            ReportStatus("Appairage réussi et enregistré sur ce PC.");
        });
    }

    private void ShowFromTray()
    {
        if (_closed || IsDisposed)
        {
            return;
        }

        Show();
        WindowState = FormWindowState.Normal;
        Activate();
    }

    private void UpdateTechnicalSummary()
    {
        string summary = BuildTechnicalSummary();
        if (summary != _lastTechSummary)
        {
            _lastTechSummary = summary;
            _techSummaryLabel.Text = summary;
        }
    }

    private string BuildTechnicalSummary()
    {
        int micPort = _micStatusProvider?.Invoke().Port ?? MicAudioReceiver.DefaultPort;
        int gameAudioPort = _gameAudioStatusProvider?.Invoke().Port ?? GameAudioLoopbackSender.DefaultPort;
        string header = $"UDP : 0.0.0.0:{NetworkEnvironment.UdpPort}  •  Micro : {micPort}  •  Son jeu : {gameAudioPort}";
        string rfcommLine = $"RFCOMM : {RfcommUuid}  •  {_rfcommStatus}";
        string gamepadLine = "Manette : inactive";
        if (_gamepadDiagnosticsProvider is not null)
        {
            GamepadDiagnostics g = _gamepadDiagnosticsProvider();
            string latencyLine = g.InjectLatencyP50Ms is double p50 && g.InjectLatencyP95Ms is double p95
                ? $"Injection p50/p95 : {p50:F2} / {p95:F2} ms"
                : "Injection p50/p95 : —";
            if (g.Active || g.StateReceivedCount > 0)
            {
                string journal = g.RecentEvents.Count == 0
                    ? "—"
                    : string.Join(" | ", g.RecentEvents.Skip(Math.Max(0, g.RecentEvents.Count - 3)));
                gamepadLine =
                    $"Manette : {g.ProfileName} ({g.ViiperTarget}) • STATE : {g.StateReceivedCount} • VIIPER : {g.ViiperReportsSent} • btn=0x{g.LastButtons:X4} dpad={g.LastDpad} • {latencyLine}{Environment.NewLine}" +
                    $"Appuis : {g.ButtonDownCount} • Relâchés : {g.ButtonUpCount} • Doublons/hors ordre : {g.StaleFramesDropped} • Corrompues : {g.CorruptedFramesDropped} • Manquantes : {g.FramesMissed} • Rejetées : {g.MalformedStatesRejected} • Veilleur : {g.WatchdogReleaseCount}{Environment.NewLine}" +
                    $"Axes : LX={g.LeftX} LY={g.LeftY} RX={g.RightX} RY={g.RightY} LT={g.LeftTrigger} RT={g.RightTrigger}{Environment.NewLine}" +
                    $"Journal : {journal}";
            }
            else
            {
                gamepadLine = $"Manette : inactive (en attente d'un profil PS4 / PS5 / Xbox) • {latencyLine}";
            }
        }

        string micLine = "Micro : non initialisé";
        if (_micStatusProvider is not null)
        {
            MicAudioStatus m = _micStatusProvider();
            micLine = $"Micro tél → PC : {m.OutputDeviceName} • reçus : {m.PacketsReceived} • perdus/hors-ordre : {m.PacketsLost + m.OutOfOrderPackets} • underruns : {m.Underruns} • rattrapages : {m.Overflows}";
        }

        string gameAudioLine = "Son jeu PC → tél : en veille";
        if (_gameAudioStatusProvider is not null)
        {
            GameAudioLoopbackStatus a = _gameAudioStatusProvider();
            string startup = a.Startup ? " • démarrage" : string.Empty;
            string route = string.IsNullOrEmpty(a.OutputRoute) ? string.Empty : $" • sortie : {a.OutputRoute}";
            string fmt = string.IsNullOrEmpty(a.SourceFormat) ? string.Empty : $" • src : {a.SourceFormat}";
            string tone = a.TestToneEnabled ? " • TEST 1 kHz" : string.Empty;
            string prof = string.IsNullOrEmpty(a.Profile) ? string.Empty : $" • profil : {a.Profile.ToUpperInvariant()}";
            string sec = a.SecuredV2 ? "v2 AES-GCM" : "v1";
            string red = a.RedundancyPacketsSent > 0 ? $", red : {a.RedundancyPacketsSent}" : string.Empty;
            string rej = a.RejectedPackets > 0 ? $", rej : {a.RejectedPackets}" : string.Empty;
            string ver = a.VersionMismatchPackets > 0 ? $", verMismatch : {a.VersionMismatchPackets}" : string.Empty;
            gameAudioLine =
                $"Son jeu PC → tél [{sec}{prof}] : {a.StatusMessage}{tone}{fmt}{route} • envoyés : {a.PacketsSent} (sil : {a.SilenceFramesSent}{red}, disc : {a.Discontinuities}, file : {a.QueueDepthMs} ms/{a.QueueOverflows}, err : {a.SendErrors}, clip : {a.ClippedSamples}, lag : {a.MaxPacerLagMs:0.0} ms{rej}{ver})\n" +
                $"reçus : {a.PacketsReceived} • perdus : {a.PacketsLost} • hors-ordre : {a.OutOfOrderPackets} • underruns gigue/AT : {a.Underruns}/{a.AudioTrackUnderruns} • rattrapages/rép/plc : {a.Overflows}/{a.Repeats}/{a.ConcealedFrames}\n" +
                $"dérive : {a.DriftPpm:+#;-#;0} ppm • tampon : {a.BufferMs}/{a.TargetBufferMs} ms (AT {a.TrackBufferMs} ms, min/max {a.MinBufferMs}/{a.MaxBufferMs} ms) • temps : {a.ElapsedMs / 1000} s{startup}";
        }

        string summary =
            $"{header}{Environment.NewLine}{rfcommLine}{Environment.NewLine}{_firewallSummary}{Environment.NewLine}{gamepadLine}{Environment.NewLine}{micLine}  |  {gameAudioLine}";
        string replyPath = NetworkEnvironment.ReplyPathWarning;
        if (!string.IsNullOrEmpty(replyPath))
        {
            summary += Environment.NewLine + replyPath;
        }

        return summary;
    }

    private static string FormatSpacedCode(string code) =>
        code.Length == 6
            ? $"{code[0]} {code[1]} {code[2]}   {code[3]} {code[4]} {code[5]}"
            : code;

    private void RunOnUi(Action action)
    {
        if (_closed || IsDisposed)
        {
            return;
        }

        if (IsHandleCreated && InvokeRequired)
        {
            try
            {
                BeginInvoke(action);
            }
            catch (Exception exception) when (exception is InvalidOperationException or ObjectDisposedException)
            {
            }
        }
        else if (IsHandleCreated)
        {
            action();
        }
    }

    private static GraphicsPath CreateRoundedRectangle(Rectangle bounds, int radius)
    {
        GraphicsPath path = new();
        int diameter = Math.Max(2, radius * 2);
        Rectangle arc = new(bounds.Location, new Size(diameter, diameter));
        path.AddArc(arc, 180, 90);
        arc.X = bounds.Right - diameter;
        path.AddArc(arc, 270, 90);
        arc.Y = bounds.Bottom - diameter;
        path.AddArc(arc, 0, 90);
        arc.X = bounds.Left;
        path.AddArc(arc, 90, 90);
        path.CloseFigure();
        return path;
    }

    private sealed class RoundedCardPanel : Panel
    {
        [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
        public Color CardBackColor { get; set; } = CardBg;

        [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
        public Color BorderColor { get; set; } = CardBorder;

        [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
        public int CornerRadius { get; set; } = 12;

        public RoundedCardPanel()
        {
            DoubleBuffered = true;
            BackColor = BgDark;
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            e.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
            Rectangle rect = new(0, 0, Width - 1, Height - 1);
            if (rect.Width < 4 || rect.Height < 4)
            {
                return;
            }

            using GraphicsPath path = CreateRoundedRectangle(rect, CornerRadius);
            using SolidBrush fill = new(CardBackColor);
            using Pen border = new(BorderColor, 1F);
            e.Graphics.FillPath(fill, path);
            e.Graphics.DrawPath(border, path);
        }
    }

    private sealed class StatusPill : Panel
    {
        private string _label = "Prêt";
        private Color _dotColor = AccentCyan;

        public StatusPill()
        {
            DoubleBuffered = true;
            BackColor = BgDark;
            Font = new Font("Segoe UI", 9.5F, FontStyle.Bold);
            Size = new Size(100, 32);
        }

        public void SetState(string label, Color dotColor)
        {
            _label = label;
            _dotColor = dotColor;
            Size textSize = TextRenderer.MeasureText(label, Font);
            int targetWidth = Math.Min(360, Math.Max(82, textSize.Width + 40));
            Size = new Size(targetWidth, 32);
            Invalidate();
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            e.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
            Rectangle rect = new(0, 0, Width - 1, Height - 1);
            if (rect.Width < 4 || rect.Height < 4)
            {
                return;
            }

            using GraphicsPath path = CreateRoundedRectangle(rect, 12);
            using SolidBrush fill = new(CardBg);
            using Pen border = new(CardBorder, 1F);
            e.Graphics.FillPath(fill, path);
            e.Graphics.DrawPath(border, path);

            using SolidBrush dotBrush = new(_dotColor);
            e.Graphics.FillEllipse(dotBrush, 12, (Height - 8) / 2, 8, 8);

            Rectangle textRect = new(26, 0, Width - 34, Height);
            TextRenderer.DrawText(
                e.Graphics,
                _label,
                Font,
                textRect,
                TextPrimary,
                TextFormatFlags.Left | TextFormatFlags.VerticalCenter | TextFormatFlags.EndEllipsis | TextFormatFlags.SingleLine);
        }
    }

    private sealed class ConnectionPillCard : Panel
    {
        private readonly string _channelName;
        private string _status = "Prêt";
        private Color _dotColor = AccentCyan;

        public ConnectionPillCard(string channelName)
        {
            _channelName = channelName;
            DoubleBuffered = true;
            Dock = DockStyle.Fill;
            Height = 46;
            MinimumSize = new Size(120, 46);
            BackColor = BgDark;
        }

        protected override void OnResize(EventArgs eventargs)
        {
            base.OnResize(eventargs);
            Invalidate();
        }

        public void SetState(string status, Color dotColor)
        {
            if (_status == status && _dotColor == dotColor)
            {
                return;
            }

            _status = status;
            _dotColor = dotColor;
            Invalidate();
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            e.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
            Rectangle rect = new(0, 0, Width - 1, Height - 1);
            if (rect.Width < 4 || rect.Height < 4)
            {
                return;
            }

            using GraphicsPath path = CreateRoundedRectangle(rect, 12);
            using SolidBrush fill = new(CardBg);
            using Pen border = new(CardBorder, 1F);
            e.Graphics.FillPath(fill, path);
            e.Graphics.DrawPath(border, path);

            using SolidBrush dotBrush = new(_dotColor);
            e.Graphics.FillEllipse(dotBrush, 10, (Height - 8) / 2, 8, 8);

            // Largeur utile entre le voyant (x=23) et la marge droite.
            const int nameLeft = 23;
            int right = Math.Max(nameLeft + 16, Width - 10);
            int available = right - nameLeft;
            const TextFormatFlags measureFlags =
                TextFormatFlags.NoPadding | TextFormatFlags.SingleLine;

            // Ajuste la taille des deux polices pour que nom + état tiennent toujours en entier,
            // sans jamais tronquer avec « ... » ni rogner un libellé (« Indisponible » compris).
            float scale = 1f;
            Size nameSize;
            Size statusSize;
            Font nameFont;
            Font statusFont;
            while (true)
            {
                nameFont = new Font("Segoe UI", Math.Max(6.0F, 9.0F * scale), FontStyle.Bold);
                statusFont = new Font("Segoe UI", Math.Max(5.8F, 8.5F * scale));
                nameSize = TextRenderer.MeasureText(e.Graphics, _channelName, nameFont, Size.Empty, measureFlags);
                statusSize = TextRenderer.MeasureText(e.Graphics, _status, statusFont, Size.Empty, measureFlags);
                if (nameSize.Width + statusSize.Width + 8 <= available || scale <= 0.62F)
                {
                    break;
                }
                nameFont.Dispose();
                statusFont.Dispose();
                scale -= 0.06F;
            }

            using (nameFont)
            using (statusFont)
            {
                int gap = Math.Max(4, Math.Min(10, available - nameSize.Width - statusSize.Width));
                Rectangle nameRect = new(nameLeft, 0, Math.Min(nameSize.Width + 2, available), Height);
                int statusLeft = Math.Max(nameLeft + nameRect.Width + gap, right - statusSize.Width - 2);
                Rectangle statusRect = new(statusLeft, 0, Math.Max(0, right - statusLeft), Height);

                TextRenderer.DrawText(
                    e.Graphics,
                    _channelName,
                    nameFont,
                    nameRect,
                    TextPrimary,
                    TextFormatFlags.Left | TextFormatFlags.VerticalCenter | measureFlags);
                TextRenderer.DrawText(
                    e.Graphics,
                    _status,
                    statusFont,
                    statusRect,
                    _dotColor,
                    TextFormatFlags.Right | TextFormatFlags.VerticalCenter | measureFlags);
            }
        }
    }

    private sealed class RoundedButton : Button
    {
        [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
        public bool IsPrimary { get; set; } = true;

        [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
        public Color AccentColor { get; set; } = AccentCyan;
        private bool _hovered;

        public RoundedButton()
        {
            SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer, true);
            FlatStyle = FlatStyle.Flat;
            FlatAppearance.BorderSize = 0;
            Cursor = Cursors.Hand;
            Font = new Font("Segoe UI", 10.5F, FontStyle.Bold);
            Padding = new Padding(24, 0, 24, 0);
            AutoSize = true;
            AutoSizeMode = AutoSizeMode.GrowAndShrink;
            Height = 44;
        }

        public override Size GetPreferredSize(Size proposedSize)
        {
            Size textSize = TextRenderer.MeasureText(Text, Font);
            return new Size(textSize.Width + 48, 44);
        }

        protected override void OnMouseEnter(EventArgs e)
        {
            _hovered = true;
            Invalidate();
            base.OnMouseEnter(e);
        }

        protected override void OnMouseLeave(EventArgs e)
        {
            _hovered = false;
            Invalidate();
            base.OnMouseLeave(e);
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            e.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
            using SolidBrush parentBg = new(Parent?.BackColor ?? CardBg);
            e.Graphics.FillRectangle(parentBg, ClientRectangle);

            Rectangle rect = new(0, 0, Width - 1, Height - 1);
            if (rect.Width < 4 || rect.Height < 4)
            {
                return;
            }

            Color fillColor = !Enabled
                ? Color.FromArgb(30, 41, 59)
                : IsPrimary
                    ? (_hovered ? ControlPaint.Light(AccentColor, 0.15F) : AccentColor)
                    : (_hovered ? Color.FromArgb(34, 46, 66) : Color.FromArgb(24, 33, 48));
            Color borderColor = IsPrimary ? fillColor : CardBorder;
            Color textColor = !Enabled
                ? TextSecondary
                : IsPrimary
                    ? Color.FromArgb(8, 15, 26)
                    : TextPrimary;

            using GraphicsPath path = CreateRoundedRectangle(rect, 10);
            using SolidBrush fill = new(fillColor);
            using Pen border = new(borderColor, 1F);
            e.Graphics.FillPath(fill, path);
            e.Graphics.DrawPath(border, path);

            TextRenderer.DrawText(
                e.Graphics,
                Text,
                Font,
                ClientRectangle,
                textColor,
                TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.SingleLine);
        }
    }
}
