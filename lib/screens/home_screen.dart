import 'dart:ui';
import 'package:flutter/foundation.dart';
import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../models/download_task.dart';
import '../models/media_info.dart';
import '../services/native_downloader_service.dart';
import '../services/settings_service.dart';
import '../services/terabox_service.dart';
import '../utils/url_detector.dart';
import '../widgets/download_task_card.dart';
import '../widgets/format_selector_sheet.dart';
import '../widgets/liquid_button.dart';
import '../widgets/liquid_glass_card.dart';
import '../widgets/liquid_text_field.dart';
import '../widgets/theme_toggle_button.dart';

class HomeScreen extends StatefulWidget {
  const HomeScreen({super.key});

  @override
  State<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends State<HomeScreen> with WidgetsBindingObserver {
  final TextEditingController _urlController = TextEditingController();
  bool _isFetching = false;
  String? _detectedPlatformName;
  String? _detectedPlatformIcon;
  SupportedPlatform _platform = SupportedPlatform.generic;
  bool _showInlineGrabfy = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _urlController.addListener(_onUrlChanged);
    _checkInitialClipboardAndIntent();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _urlController.dispose();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _checkPendingSharedIntent();
    }
  }

  Future<void> _checkInitialClipboardAndIntent() async {
    await _checkPendingSharedIntent();
    if (_urlController.text.isEmpty &&
        SettingsService.instance.autoPasteClipboard) {
      _pasteFromClipboard();
    }
  }

  Future<void> _checkPendingSharedIntent() async {
    final shared = await NativeDownloaderService.instance.getPendingSharedText();
    if (shared != null && shared.isNotEmpty) {
      final extracted = UrlDetector.extractUrl(shared);
      if (extracted != null) {
        setState(() {
          _urlController.text = extracted;
        });
        _inspectMedia();
      }
    }
  }

  void _onUrlChanged() {
    final text = _urlController.text.trim();
    if (text.isNotEmpty) {
      final plat = UrlDetector.identifyPlatform(text);
      final isIg = plat == SupportedPlatform.instagram;
      if (isIg) {
        Clipboard.setData(ClipboardData(text: text));
      }
      setState(() {
        _platform = plat;
        _detectedPlatformName = UrlDetector.getPlatformName(plat);
        _detectedPlatformIcon = UrlDetector.getPlatformIcon(plat);
        if (isIg) {
          _showInlineGrabfy = true;
        }
      });
    } else {
      setState(() {
        _detectedPlatformName = null;
        _detectedPlatformIcon = null;
        _showInlineGrabfy = false;
      });
    }
  }

  Future<void> _pasteFromClipboard() async {
    final data = await Clipboard.getData('text/plain');
    final text = data?.text?.trim();
    if (text != null && text.isNotEmpty) {
      final extracted = UrlDetector.extractUrl(text);
      if (extracted != null) {
        setState(() {
          _urlController.text = extracted;
        });
        HapticFeedback.selectionClick();
      }
    }
  }

  Future<void> _inspectMedia() async {
    final url = _urlController.text.trim();
    if (url.isEmpty) {
      _showToast('Please paste a media URL');
      return;
    }

    setState(() => _isFetching = true);

    // If TeraBox link, resolve direct download URL
    if (UrlDetector.isTeraBox(url)) {
      try {
        final teraRes = await TeraBoxService.instance.resolve(url);
        if (!mounted) return;
        if (teraRes.success && teraRes.primaryFile != null) {
          final f = teraRes.primaryFile!;
          _openFormatSelector(
            MediaInfo(
              id: 'terabox_${DateTime.now().millisecondsSinceEpoch}',
              title: f.title,
              duration: Duration.zero,
              thumbnail: f.thumbnail ?? '',
              uploader: 'TeraBox Cloud',
              webpageUrl: f.downloadUrl,
              description: f.sizeFormatted ?? '',
              formats: [
                MediaFormat(
                  formatId: 'original',
                  formatNote: f.sizeFormatted != null
                      ? 'Original File (${f.sizeFormatted})'
                      : 'Original File (Direct Stream)',
                  ext: f.title.contains('.') ? f.title.split('.').last : 'mp4',
                  vcodec: 'h264',
                  acodec: 'aac',
                  filesize: f.sizeBytes ?? 0,
                  fps: 30,
                  height: 1080,
                  width: 1920,
                  tbr: 0,
                ),
              ],
            ),
          );
          return;
        } else {
          _showTeraBoxNoticeDialog(url, teraRes.errorMessage);
          return;
        }
      } catch (e) {
        if (!mounted) return;
        _showTeraBoxNoticeDialog(url, e.toString());
        return;
      } finally {
        if (mounted) setState(() => _isFetching = false);
      }
    }

    try {
      final info = await NativeDownloaderService.instance.fetchMediaInfo(url);
      if (!mounted) return;

      if (info != null) {
        _openFormatSelector(info);
      } else {
        _openFallbackFormatSelector(url);
      }
    } catch (e) {
      if (!mounted) return;
      _openFallbackFormatSelector(url);
    } finally {
      if (mounted) setState(() => _isFetching = false);
    }
  }

  void _openFallbackFormatSelector(String url) {
    final plat = UrlDetector.identifyPlatform(url);
    final platName = UrlDetector.getPlatformName(plat);
    _openFormatSelector(
      MediaInfo(
        id: 'media_${DateTime.now().millisecondsSinceEpoch}',
        title: '$platName Media',
        duration: Duration.zero,
        thumbnail: '',
        uploader: platName,
        webpageUrl: url,
        description: '',
        formats: const [],
      ),
    );
  }

  Future<void> _quickDownload() async {
    final url = _urlController.text.trim();
    if (url.isEmpty) {
      _showToast('Please paste a media URL');
      return;
    }

    final quality = SettingsService.instance.defaultQuality;
    final bitrate = SettingsService.instance.defaultBitrate;
    final isAudio = quality.contains('audio') || quality.contains('mp3');
    final plat = UrlDetector.identifyPlatform(url);
    final platName = UrlDetector.getPlatformName(plat);

    // If TeraBox link, check resolution before starting
    if (UrlDetector.isTeraBox(url)) {
      setState(() => _isFetching = true);
      try {
        final teraRes = await TeraBoxService.instance.resolve(url);
        if (!mounted) return;
        if (teraRes.success && teraRes.primaryFile != null) {
          final f = teraRes.primaryFile!;
          await NativeDownloaderService.instance.startDownload(
            url: f.downloadUrl,
            title: f.title,
            thumbnail: f.thumbnail ?? '',
            quality: quality,
            isAudioOnly: isAudio,
            audioBitrate: bitrate,
          );
          _urlController.clear();
          _showToast('Download started in background');
          return;
        } else {
          _showTeraBoxNoticeDialog(url, teraRes.errorMessage);
          return;
        }
      } catch (e) {
        if (!mounted) return;
        _showTeraBoxNoticeDialog(url, e.toString());
        return;
      } finally {
        if (mounted) setState(() => _isFetching = false);
      }
    }

    await NativeDownloaderService.instance.startDownload(
      url: url,
      title: '$platName Media',
      quality: quality,
      isAudioOnly: isAudio,
      audioBitrate: bitrate,
    );

    _urlController.clear();
    _showToast('Download started in background');
  }

  void _showTeraBoxNoticeDialog(String url, String? message) {
    showDialog(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: const Color(0xFF131824),
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(20),
          side: BorderSide(
            color: Colors.white.withValues(alpha: 0.15),
            width: 0.8,
          ),
        ),
        title: const Row(
          children: [
            Icon(Icons.cloud_download_rounded, color: Color(0xFF38BDF8), size: 26),
            SizedBox(width: 10),
            Expanded(
              child: Text(
                'TeraBox सुरक्षा सूचना',
                style: TextStyle(
                  fontSize: 17,
                  fontWeight: FontWeight.bold,
                  color: Colors.white,
                ),
              ),
            ),
          ],
        ),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            const Text(
              'TeraBox Cloudflare सुरक्षा या लॉगिन सत्यापन की आवश्यकता है। TeraBox सर्वर सीधे ऑटोमेशन को सुरक्षित कोड/कैप्चा से रोक रहा है।',
              style: TextStyle(color: Colors.white, fontSize: 13, height: 1.4),
            ),
            const SizedBox(height: 12),
            Container(
              padding: const EdgeInsets.all(12),
              decoration: BoxDecoration(
                color: Colors.white.withValues(alpha: 0.06),
                borderRadius: BorderRadius.circular(12),
                border: Border.all(
                  color: const Color(0xFF38BDF8).withValues(alpha: 0.25),
                  width: 0.8,
                ),
              ),
              child: const Row(
                children: [
                  Icon(Icons.open_in_browser_rounded, color: Color(0xFF38BDF8), size: 22),
                  SizedBox(width: 10),
                  Expanded(
                    child: Text(
                      '👉 नीचे "Open in Browser" बटन दबाएं और लिंक को सीधे अपने ब्राउज़र या TeraBox ऐप में 1-टैप में खोलकर देखें या डाउनलोड करें।',
                      style: TextStyle(color: Color(0xFFE2E8F0), fontSize: 12, height: 1.35),
                    ),
                  ),
                ],
              ),
            ),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () {
              Navigator.pop(ctx);
              Clipboard.setData(ClipboardData(text: url));
              _showToast('TeraBox लिंक कॉपी हो गया');
            },
            child: const Text('लिंक कॉपी करें', style: TextStyle(color: Colors.white60)),
          ),
          ElevatedButton.icon(
            style: ElevatedButton.styleFrom(
              backgroundColor: const Color(0xFF2563EB),
              shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
            ),
            icon: const Icon(Icons.shield_rounded, color: Colors.white, size: 18),
            label: const Text(
              'Ad-Free WebView',
              style: TextStyle(color: Colors.white, fontWeight: FontWeight.bold),
            ),
            onPressed: () {
              Navigator.pop(ctx);
              NativeDownloaderService.instance.openWebView(url, title: 'TeraBox Ad-Free');
              _showToast('Ad-Free WebView में खोला जा रहा है...');
            },
          ),
        ],
      ),
    );
  }

  void _openFormatSelector(MediaInfo info) {
    showModalBottomSheet(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (ctx) => FormatSelectorSheet(
        info: info,
        onDownload: ({
          required String quality,
          required bool isAudioOnly,
          required String audioBitrate,
          String? customTitle,
        }) async {
          await NativeDownloaderService.instance.startDownload(
            url: info.webpageUrl.isNotEmpty ? info.webpageUrl : _urlController.text.trim(),
            title: info.title,
            thumbnail: info.thumbnail,
            quality: quality,
            isAudioOnly: isAudioOnly,
            audioBitrate: audioBitrate,
            customTitle: customTitle,
          );
          _urlController.clear();
          _showToast('Added to download queue');
        },
      ),
    );
  }

  void _showToast(String msg) {
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        content: Text(
          msg,
          style: const TextStyle(fontWeight: FontWeight.w600, color: Colors.white),
        ),
        backgroundColor: const Color(0xFF1E2638),
        behavior: SnackBarBehavior.floating,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(14),
          side: BorderSide(
            color: Colors.white.withValues(alpha: 0.15),
            width: 0.8,
          ),
        ),
      ),
    );
  }

  void _showErrorDialog(dynamic error) {
    String cleanMessage = error.toString();
    if (error is PlatformException) {
      cleanMessage = error.message ?? error.code;
    }

    // Strip verbose Java/Kotlin stack traces if present
    final stackIdx = cleanMessage.indexOf('\n\tat ');
    if (stackIdx != -1) {
      cleanMessage = cleanMessage.substring(0, stackIdx).trim();
    }
    final ytExIdx = cleanMessage.indexOf('com.yausername.youtubedl_android.');
    if (ytExIdx > 0) {
      cleanMessage = cleanMessage.substring(0, ytExIdx).trim();
      if (cleanMessage.endsWith(',')) {
        cleanMessage = cleanMessage.substring(0, cleanMessage.length - 1).trim();
      }
    }

    if (cleanMessage.contains('HTTP Error 403') || cleanMessage.contains('Forbidden')) {
      cleanMessage = 'Access was restricted by the platform. The media might be private or requires an account login.';
    } else if (cleanMessage.contains('empty media response')) {
      cleanMessage = 'Instagram blocked anonymous access or this post requires an account login.';
    } else if (cleanMessage.contains('No video formats found')) {
      cleanMessage = 'No downloadable media formats were found at this link. The post may be private or image-only.';
    } else if (cleanMessage.contains('Unsupported URL') || cleanMessage.contains('is not a valid URL')) {
      cleanMessage = 'This URL does not appear to contain directly downloadable media or requires opening in a browser.';
    } else if (cleanMessage == 'fg' || cleanMessage.contains('instance not initialized')) {
      cleanMessage = 'yt-dlp engine is loading its native components. Please wait a moment and try again.';
    }

    showDialog(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: const Color(0xFF131824),
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(20),
          side: BorderSide(
            color: Colors.white.withValues(alpha: 0.15),
            width: 0.8,
          ),
        ),
        title: const Row(
          children: [
            Icon(Icons.warning_amber_rounded, color: Color(0xFFF87171), size: 26),
            SizedBox(width: 10),
            Text('Download Notice',
                style: TextStyle(color: Colors.white, fontSize: 16, fontWeight: FontWeight.w700)),
          ],
        ),
        content: SingleChildScrollView(
          child: Text(
            cleanMessage,
            style: TextStyle(
              color: Colors.white.withValues(alpha: 0.85),
              fontSize: 13,
              height: 1.4,
            ),
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: const Text('Dismiss', style: TextStyle(color: Colors.white70)),
          ),
          if (_urlController.text.trim().isNotEmpty)
            ElevatedButton.icon(
              style: ElevatedButton.styleFrom(
                backgroundColor: const Color(0xFF16A34A),
                shape: RoundedRectangleBorder(
                  borderRadius: BorderRadius.circular(10),
                ),
              ),
              icon: const Icon(Icons.shield_rounded, color: Colors.white, size: 16),
              label: const Text('Ad-Free WebView', style: TextStyle(color: Colors.white)),
              onPressed: () {
                final target = _urlController.text.trim();
                Navigator.pop(ctx);
                NativeDownloaderService.instance.openWebView(target);
              },
            ),
          ElevatedButton(
            style: ElevatedButton.styleFrom(
              backgroundColor: const Color(0xFF0A84FF),
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(10),
              ),
            ),
            onPressed: () {
              Navigator.pop(ctx);
              NativeDownloaderService.instance.updateEngine();
            },
            child: const Text('Update Engine', style: TextStyle(color: Colors.white)),
          ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: SettingsService.instance,
      builder: (context, _) {
        final theme = SettingsService.instance;
        final isDark = theme.isDarkTheme;

        return Scaffold(
          backgroundColor: theme.backgroundColor,
          body: Stack(
            children: [
              // Subtle Ambient Background Glows
              Positioned(
                top: -60,
                right: -60,
                child: Container(
                  width: 240,
                  height: 240,
                  decoration: BoxDecoration(
                    shape: BoxShape.circle,
                    color: const Color(0xFF0A84FF).withValues(alpha: isDark ? 0.12 : 0.06),
                  ),
                ),
              ),
              Positioned(
                top: 280,
                left: -80,
                child: Container(
                  width: 220,
                  height: 220,
                  decoration: BoxDecoration(
                    shape: BoxShape.circle,
                    color: const Color(0xFF9333EA).withValues(alpha: isDark ? 0.08 : 0.04),
                  ),
                ),
              ),

              SafeArea(
                bottom: false,
                child: CustomScrollView(
                  physics: const BouncingScrollPhysics(),
                  slivers: [
                    // Top App Bar
                    SliverToBoxAdapter(
                      child: Padding(
                        padding: const EdgeInsets.fromLTRB(20, 16, 20, 14),
                        child: Row(
                          mainAxisAlignment: MainAxisAlignment.spaceBetween,
                          children: [
                            Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Row(
                                  children: [
                                    Text(
                                      'RV ',
                                      style: TextStyle(
                                        color: theme.primaryTextColor,
                                        fontSize: 26,
                                        fontWeight: FontWeight.w900,
                                        letterSpacing: -0.5,
                                      ),
                                    ),
                                    const Text(
                                      'Downloader',
                                      style: TextStyle(
                                        color: Color(0xFF38BDF8),
                                        fontSize: 26,
                                        fontWeight: FontWeight.w900,
                                        letterSpacing: -0.5,
                                      ),
                                    ),
                                  ],
                                ),
                                const SizedBox(height: 2),
                                Text(
                                  'Personal Media Downloader powered by yt-dlp',
                                  style: TextStyle(
                                    color: theme.secondaryTextColor,
                                    fontSize: 12,
                                    fontWeight: FontWeight.w500,
                                  ),
                                ),
                              ],
                            ),

                            // Top Right: Theme Toggle Button + Engine Status Capsule
                            Row(
                              children: [
                                const ThemeToggleButton(),
                                const SizedBox(width: 8),
                                ListenableBuilder(
                                  listenable: NativeDownloaderService.instance,
                                  builder: (context, _) {
                                    final ver = NativeDownloaderService.instance.engineVersion;
                                    return Container(
                                      padding: const EdgeInsets.symmetric(
                                          horizontal: 10, vertical: 7),
                                      decoration: BoxDecoration(
                                        color: isDark
                                            ? Colors.white.withValues(alpha: 0.07)
                                            : Colors.white,
                                        borderRadius: BorderRadius.circular(14),
                                        border: Border.all(
                                          color: isDark
                                              ? Colors.white.withValues(alpha: 0.15)
                                              : const Color(0xFFE2E8F0),
                                          width: 0.8,
                                        ),
                                        boxShadow: [
                                          BoxShadow(
                                            color: theme.shadowColor,
                                            blurRadius: 10,
                                            offset: const Offset(0, 3),
                                          ),
                                        ],
                                      ),
                                      child: Row(
                                        mainAxisSize: MainAxisSize.min,
                                        children: [
                                          Container(
                                            width: 7,
                                            height: 7,
                                            decoration: const BoxDecoration(
                                              shape: BoxShape.circle,
                                              color: Color(0xFF34D399),
                                            ),
                                          ),
                                          const SizedBox(width: 6),
                                          Text(
                                            ver.split(' ').first,
                                            style: TextStyle(
                                              color: isDark
                                                  ? Colors.white.withValues(alpha: 0.8)
                                                  : const Color(0xFF0F172A),
                                              fontSize: 11,
                                              fontWeight: FontWeight.w600,
                                            ),
                                          ),
                                        ],
                                      ),
                                    );
                                  },
                                ),
                              ],
                            ),
                          ],
                        ),
                      ),
                    ),

                // URL Input Card
                SliverToBoxAdapter(
                  child: Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 16),
                    child: LiquidGlassCard(
                      borderRadius: 24,
                      padding: const EdgeInsets.all(18),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Row(
                            children: [
                              Text(
                                'DOWNLOAD MEDIA',
                                style: TextStyle(
                                  color: theme.secondaryTextColor,
                                  fontSize: 11,
                                  fontWeight: FontWeight.w800,
                                  letterSpacing: 0.5,
                                ),
                              ),
                              if (_detectedPlatformName != null) ...[
                                const Spacer(),
                                Container(
                                  padding: const EdgeInsets.symmetric(
                                      horizontal: 8, vertical: 2),
                                  decoration: BoxDecoration(
                                    color: const Color(0xFF0A84FF)
                                        .withValues(alpha: isDark ? 0.2 : 0.12),
                                    borderRadius: BorderRadius.circular(8),
                                    border: Border.all(
                                      color: const Color(0xFF38BDF8)
                                          .withValues(alpha: 0.4),
                                      width: 0.7,
                                    ),
                                  ),
                                  child: Text(
                                    '$_detectedPlatformIcon $_detectedPlatformName',
                                    style: const TextStyle(
                                      color: Color(0xFF38BDF8),
                                      fontSize: 11,
                                      fontWeight: FontWeight.w700,
                                    ),
                                  ),
                                ),
                              ],
                            ],
                          ),
                          const SizedBox(height: 12),

                          // Text input
                          LiquidTextField(
                            controller: _urlController,
                            hintText:
                                'Paste TeraBox, Instagram, YouTube, TikTok link...',
                            prefixIcon: Icon(
                              Icons.link_rounded,
                              color: theme.secondaryTextColor,
                              size: 22,
                            ),
                            onPaste: _pasteFromClipboard,
                            onSubmitted: (_) => _inspectMedia(),
                          ),
                          const SizedBox(height: 14),

                          // Action Buttons
                          Row(
                            children: [
                              Expanded(
                                flex: 3,
                                child: LiquidButton(
                                  gradient: const LinearGradient(
                                    colors: [Color(0xFF0A84FF), Color(0xFF0066CC)],
                                  ),
                                  isLoading: _isFetching,
                                  onTap: _inspectMedia,
                                  child: const Row(
                                    mainAxisAlignment: MainAxisAlignment.center,
                                    children: [
                                      Icon(Icons.tune_rounded,
                                          color: Colors.white, size: 18),
                                      SizedBox(width: 8),
                                      Text(
                                        'Quality Options',
                                        style: TextStyle(
                                          color: Colors.white,
                                          fontSize: 14,
                                          fontWeight: FontWeight.w700,
                                        ),
                                      ),
                                    ],
                                  ),
                                ),
                              ),
                              const SizedBox(width: 10),
                              Expanded(
                                flex: 2,
                                child: LiquidButton(
                                  backgroundColor: isDark
                                      ? Colors.white.withValues(alpha: 0.08)
                                      : const Color(0xFFF1F5F9),
                                  onTap: _quickDownload,
                                  child: Row(
                                    mainAxisAlignment: MainAxisAlignment.center,
                                    children: [
                                      const Icon(Icons.bolt_rounded,
                                          color: Color(0xFF38BDF8), size: 18),
                                      const SizedBox(width: 4),
                                      Text(
                                        'Quick DL',
                                        style: TextStyle(
                                          color: isDark ? Colors.white : const Color(0xFF0F172A),
                                          fontSize: 13,
                                          fontWeight: FontWeight.w700,
                                        ),
                                      ),
                                    ],
                                  ),
                                ),
                              ),
                            ],
                          ),
                          const SizedBox(height: 10),
                          LiquidButton(
                            backgroundColor: isDark
                                ? const Color(0xFF16A34A).withValues(alpha: 0.16)
                                : const Color(0xFFDCFCE7),
                            onTap: () {
                              final raw = _urlController.text.trim();
                              final targetUrl = raw.isNotEmpty
                                  ? (UrlDetector.extractUrl(raw) ?? 'https://www.google.com/search?q=${Uri.encodeComponent(raw)}')
                                  : 'https://www.google.com';
                              NativeDownloaderService.instance.openWebView(
                                targetUrl,
                                title: 'Ad-Free Browser & Media Sniffer',
                              );
                            },
                            child: Row(
                              mainAxisAlignment: MainAxisAlignment.center,
                              children: [
                                const Icon(Icons.shield_rounded,
                                    color: Color(0xFF22C55E), size: 17),
                                const SizedBox(width: 8),
                                Text(
                                  'Ad-Free WebView & Media Sniffer (Any Site)',
                                  style: TextStyle(
                                    color: isDark ? const Color(0xFF4ADE80) : const Color(0xFF15803D),
                                    fontSize: 12.5,
                                    fontWeight: FontWeight.w700,
                                  ),
                                ),
                              ],
                            ),
                          ),
                        ],
                      ),
                    ),
                  ),
                ),

                const SliverToBoxAdapter(child: SizedBox(height: 20)),

                // Tasks List Header
                SliverToBoxAdapter(
                  child: Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 20),
                    child: Row(
                      mainAxisAlignment: MainAxisAlignment.spaceBetween,
                      children: [
                        Text(
                          'DOWNLOAD QUEUE & ACTIVITY',
                          style: TextStyle(
                            color: theme.secondaryTextColor,
                            fontSize: 11,
                            fontWeight: FontWeight.w800,
                            letterSpacing: 0.5,
                          ),
                        ),
                        ListenableBuilder(
                          listenable: NativeDownloaderService.instance,
                          builder: (context, _) {
                            final tasks = NativeDownloaderService.instance.tasks;
                            if (tasks.isEmpty) return const SizedBox.shrink();
                            return GestureDetector(
                              onTap: () => NativeDownloaderService.instance
                                  .clearCompletedTasks(),
                              child: Text(
                                'Clear finished',
                                style: TextStyle(
                                  color: theme.secondaryTextColor,
                                  fontSize: 11,
                                  fontWeight: FontWeight.w600,
                                ),
                              ),
                            );
                          },
                        ),
                      ],
                    ),
                  ),
                ),

                const SliverToBoxAdapter(child: SizedBox(height: 10)),

                if (_showInlineGrabfy)
                  SliverToBoxAdapter(
                    child: Padding(
                      padding: const EdgeInsets.fromLTRB(20, 0, 20, 16),
                      child: LiquidGlassCard(
                        padding: const EdgeInsets.all(10),
                        borderRadius: 20,
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Row(
                              children: [
                                const Icon(Icons.shield_rounded, color: Color(0xFF22C55E), size: 16),
                                const SizedBox(width: 6),
                                Expanded(
                                  child: Text(
                                    'Grabfy (Ad-Free) • Link copied! Neeche Paste karein',
                                    style: TextStyle(
                                      color: theme.primaryTextColor,
                                      fontSize: 12,
                                      fontWeight: FontWeight.w700,
                                    ),
                                  ),
                                ),
                                GestureDetector(
                                  onTap: () => setState(() => _showInlineGrabfy = false),
                                  child: Icon(Icons.close_rounded, color: theme.secondaryTextColor, size: 20),
                                ),
                              ],
                            ),
                            const SizedBox(height: 8),
                            SizedBox(
                              height: 500,
                              child: ClipRRect(
                                borderRadius: BorderRadius.circular(14),
                                child: AndroidView(
                                  viewType: 'com.rvbhati.rvdownloader/inline_webview',
                                  creationParams: const {'url': 'https://grabfy.com/hi/'},
                                  creationParamsCodec: const StandardMessageCodec(),
                                  gestureRecognizers: <Factory<OneSequenceGestureRecognizer>>{
                                    Factory<OneSequenceGestureRecognizer>(
                                      () => EagerGestureRecognizer(),
                                    ),
                                  },
                                ),
                              ),
                            ),
                          ],
                        ),
                      ),
                    ),
                  ),

                // Tasks Sliver List
                ListenableBuilder(
                  listenable: NativeDownloaderService.instance,
                  builder: (context, _) {
                    final tasks = NativeDownloaderService.instance.tasks;

                    if (tasks.isEmpty) {
                      return SliverToBoxAdapter(
                        child: Padding(
                          padding: const EdgeInsets.symmetric(
                              horizontal: 20, vertical: 40),
                          child: Center(
                            child: Column(
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                Icon(
                                  Icons.cloud_download_outlined,
                                  size: 48,
                                  color: theme.subtleTextColor,
                                ),
                                const SizedBox(height: 12),
                                Text(
                                  'No active downloads',
                                  style: TextStyle(
                                    color: theme.primaryTextColor,
                                    fontSize: 14,
                                    fontWeight: FontWeight.w600,
                                  ),
                                ),
                                const SizedBox(height: 4),
                                Text(
                                  'Paste a link above to start downloading media',
                                  style: TextStyle(
                                    color: theme.secondaryTextColor,
                                    fontSize: 12,
                                  ),
                                ),
                              ],
                            ),
                          ),
                        ),
                      );
                    }

                    return SliverList(
                      delegate: SliverChildBuilderDelegate(
                        (context, index) {
                          final task = tasks[index];
                          return DownloadTaskCard(task: task);
                        },
                        childCount: tasks.length,
                      ),
                    );
                  },
                ),

                // Bottom padding
                const SliverToBoxAdapter(child: SizedBox(height: 100)),
              ],
            ),
          ),
        ],
      ),
    );
      },
    );
  }
}
