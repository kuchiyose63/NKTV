import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

void main() {
  runApp(const NadaKtvApp());
}

class VersionEntry {
  final String version;
  final String notes;
  const VersionEntry(this.version, this.notes);
}

class LyricLine {
  final int timeMs;
  final String text;
  const LyricLine(this.timeMs, this.text);
}

const String appVersionName = String.fromEnvironment('APP_VERSION', defaultValue: '1.10.0');
const String appVersionCode = String.fromEnvironment('APP_CODE', defaultValue: '13');

const List<VersionEntry> versionHistory = [
  VersionEntry(
    '1.10.0',
    'Integrasi youtubedl-android (yt-dlp + FFmpeg) dengan progress bar download, auto-save YouTube API Key permanen, dan download MP3 ke Music/NadaKTV/Instrumental.',
  ),
  VersionEntry(
    '1.9.1',
    'Folder publik Music/NadaKTV/, SnackBar otomatis hilang 3 detik, banner Stop Rekaman di layar utama, Mic UNPROCESSED + High-Pass Filter + Soft Limiter, Lirik Highlight Wipe (ShaderMask), & Sync Offset ±0.5s.',
  ),
  VersionEntry(
    '1.9.0',
    'Kompresi rekaman & mix ke M4A/AAC, Mic Boost, Live Mic Monitor ala Smule, dan pilihan Audio Output (Otomatis / Speaker HP / Bluetooth).',
  ),
];

class NadaKtvApp extends StatelessWidget {
  const NadaKtvApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'NadaKTV',
      debugShowCheckedModeBanner: false,
      theme: ThemeData.dark(useMaterial3: true).copyWith(
        colorScheme: ColorScheme.fromSeed(
          seedColor: const Color(0xFF7C4DFF),
          brightness: Brightness.dark,
        ),
        scaffoldBackgroundColor: const Color(0xFF090412),
      ),
      home: const NadaKtvHome(),
    );
  }
}

class NadaKtvHome extends StatefulWidget {
  const NadaKtvHome({super.key});

  @override
  State<NadaKtvHome> createState() => _NadaKtvHomeState();
}

class _NadaKtvHomeState extends State<NadaKtvHome> {
  static const MethodChannel _channel = MethodChannel('com.mastiwul.nadaktv/audio');

  String _songTitle = 'Belum ada lagu dipilih';
  String _ytApiKey = '';
  bool _isPlaying = false;
  bool _isRecording = false;
  bool _hasRecording = false;
  bool _isMixing = false;
  bool _isSearchingLrc = false;
  bool _isPreviewPlaying = false;
  String _previewName = '';

  bool _isDownloadingYt = false;
  double _ytProgress = 0.0;
  String _ytStatus = '';
  Timer? _dlProgressTimer;

  int _positionMs = 0;
  int _lyricOffsetMs = 0;
  int _durationMs = 1;
  double _micLevel = 0.0;
  double _musicGain = 1.0;

  bool _noiseCut = false;
  bool _echoCancel = false;
  bool _reverb = false;
  bool _liveMonitor = false;
  String _audioOutputMode = 'auto';

  List<LyricLine> _lyrics = [
    const LyricLine(0, 'Pilih MP3 & LRC lokal, atau ketuk Lirik untuk cari online'),
  ];
  final ScrollController _scrollController = ScrollController();
  Timer? _pollTimer;
  int _lastActiveIndex = -1;

  @override
  void initState() {
    super.initState();
    _syncMicOptions();
    _loadSavedYtApiKey();
    _pollTimer = Timer.periodic(const Duration(milliseconds: 100), (_) => _pollState());
  }

  @override
  void dispose() {
    _pollTimer?.cancel();
    _dlProgressTimer?.cancel();
    _scrollController.dispose();
    super.dispose();
  }

  Future<void> _loadSavedYtApiKey() async {
    try {
      final saved = await _channel.invokeMethod<String>('getYtApiKey');
      if (saved != null && mounted) {
        setState(() => _ytApiKey = saved);
      }
    } catch (_) {}
  }

  int get _effectivePosMs => (_positionMs + _lyricOffsetMs).clamp(0, 99999999);

  Future<void> _pollState() async {
    try {
      final res = await _channel.invokeMapMethod<String, dynamic>('getMusicState');
      if (res == null || !mounted) return;
      final newPos = (res['position'] as num?)?.toInt() ?? 0;
      final newDur = (res['duration'] as num?)?.toInt() ?? 1;
      final newPlay = res['isPlaying'] as bool? ?? false;
      final newRec = res['isRecording'] as bool? ?? false;
      final newLvl = (res['micLevel'] as num?)?.toDouble() ?? 0.0;
      final newPrev = res['isPreviewPlaying'] as bool? ?? false;
      final newPrevName = res['previewName'] as String? ?? '';

      setState(() {
        _positionMs = newPos;
        _durationMs = newDur < 1 ? 1 : newDur;
        _isPlaying = newPlay;
        _isRecording = newRec;
        _micLevel = newLvl;
        _isPreviewPlaying = newPrev;
        _previewName = newPrevName;
      });

      final idx = _activeLyricIndex();
      if (idx != _lastActiveIndex && _lyrics.length > 1 && _scrollController.hasClients) {
        _lastActiveIndex = idx;
        final targetOffset = (idx * 58.0 - 110.0).clamp(0.0, _scrollController.position.maxScrollExtent);
        _scrollController.animateTo(
          targetOffset,
          duration: const Duration(milliseconds: 380),
          curve: Curves.easeOutCubic,
        );
      }
    } catch (_) {}
  }

  int _activeLyricIndex() {
    final pos = _effectivePosMs;
    int active = 0;
    for (int i = 0; i < _lyrics.length; i++) {
      if (_lyrics[i].timeMs <= pos) {
        active = i;
      } else {
        break;
      }
    }
    return active;
  }

  double _activeLineProgress(int idx) {
    if (idx < 0 || idx >= _lyrics.length) return 0.0;
    final start = _lyrics[idx].timeMs;
    final end = (idx + 1 < _lyrics.length) ? _lyrics[idx + 1].timeMs : (start + 4000);
    final dur = (end - start).clamp(500, 15000);
    return ((_effectivePosMs - start) / dur).clamp(0.0, 1.0);
  }

  void _showSnack(String msg, {SnackBarAction? action}) {
    if (!mounted) return;
    ScaffoldMessenger.of(context)
      ..clearSnackBars()
      ..showSnackBar(
        SnackBar(
          content: Text(msg),
          duration: const Duration(seconds: 3),
          action: action,
        ),
      );
  }

  Future<void> _syncMicOptions() async {
    try {
      await _channel.invokeMethod('setMicOptions', {
        'noiseCut': _noiseCut,
        'echoCancel': _echoCancel,
        'reverb': _reverb,
        'liveMonitor': _liveMonitor,
        'micBoost': 2.8,
      });
    } catch (_) {}
  }

  Future<void> _setAudioOutputMode(String mode) async {
    HapticFeedback.selectionClick();
    setState(() => _audioOutputMode = mode);
    try {
      await _channel.invokeMethod('setAudioOutputMode', {'mode': mode});
    } catch (_) {}
  }

  Future<void> _setMusicGain(double val) async {
    setState(() => _musicGain = val);
    try {
      await _channel.invokeMethod('setMusicGain', {'gain': val});
    } catch (_) {}
  }

  Future<void> _stopPreview() async {
    HapticFeedback.lightImpact();
    try {
      await _channel.invokeMethod('stopPreview');
      if (mounted) {
        setState(() {
          _isPreviewPlaying = false;
          _previewName = '';
        });
      }
    } catch (_) {}
  }

  Future<void> _pickAudio() async {
    try {
      final res = await _channel.invokeMapMethod<String, dynamic>('pickAudio');
      if (res != null && mounted) {
        setState(() {
          _songTitle = res['title'] as String? ?? 'Musik Karaoke';
          _durationMs = ((res['duration'] as num?)?.toInt() ?? 1).clamp(1, 99999999);
          _positionMs = 0;
          _isPlaying = false;
        });
      }
    } on PlatformException catch (e) {
      _showSnack(e.message ?? 'Gagal memuat file MP3');
    }
  }

  Future<void> _pickLrc() async {
    try {
      final res = await _channel.invokeMethod<List<dynamic>>('pickLrc');
      if (res != null && mounted) {
        final parsed = res.map((e) {
          final m = Map<String, dynamic>.from(e as Map);
          return LyricLine((m['timeMs'] as num).toInt(), m['text'] as String);
        }).toList();
        if (parsed.isNotEmpty) {
          setState(() => _lyrics = parsed);
          _showSnack('${parsed.length} baris lirik dimuat!');
        } else {
          _showSnack('Format file .lrc tidak valid atau kosong');
        }
      }
    } on PlatformException catch (e) {
      _showSnack(e.message ?? 'Gagal membaca file LRC');
    }
  }

  Future<void> _openWebVocalRemover() async {
    try {
      final res = await _channel.invokeMapMethod<String, dynamic>('openWebVocalRemover');
      if (res != null && mounted) {
        setState(() {
          _songTitle = res['title'] as String? ?? 'Web Instrumental';
          _durationMs = ((res['duration'] as num?)?.toInt() ?? 1).clamp(1, 99999999);
          _positionMs = 0;
          _isPlaying = false;
        });
        _showSnack('Tersimpan di Music/NadaKTV/Instrumental: $_songTitle');
      }
    } on PlatformException catch (e) {
      _showSnack(e.message ?? 'Gagal membuka Web AI Vocal Remover');
    }
  }

  void _startDownloadProgressPolling() {
    _dlProgressTimer?.cancel();
    _dlProgressTimer = Timer.periodic(const Duration(milliseconds: 500), (_) async {
      try {
        final p = await _channel.invokeMapMethod<String, dynamic>('getDownloadProgress');
        if (p == null || !mounted) return;
        setState(() {
          _ytProgress = ((p['progress'] as num?)?.toDouble() ?? 0.0) / 100.0;
          _ytStatus = p['status'] as String? ?? '';
        });
      } catch (_) {}
    });
  }

  void _stopDownloadProgressPolling() {
    _dlProgressTimer?.cancel();
    _dlProgressTimer = null;
  }

  Future<void> _showYouTubeSearchDialog() async {
    await _loadSavedYtApiKey();
    final qCtrl = TextEditingController();
    final keyCtrl = TextEditingController(text: _ytApiKey);

    if (!mounted) return;
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: const Color(0xFF1A0B2E),
        title: const Text('Cari YouTube (API v3)', style: TextStyle(color: Colors.white)),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            TextField(
              controller: qCtrl,
              style: const TextStyle(color: Colors.white),
              decoration: const InputDecoration(
                labelText: 'Judul Lagu / Artis',
                hintText: 'Contoh: Dewa 19 Kangen',
                labelStyle: TextStyle(color: Color(0xFF00E5FF)),
              ),
            ),
            const SizedBox(height: 10),
            TextField(
              controller: keyCtrl,
              obscureText: true,
              style: const TextStyle(color: Colors.white),
              decoration: InputDecoration(
                labelText: 'YouTube Data API v3 Key',
                hintText: 'Tersimpan otomatis di HP',
                labelStyle: const TextStyle(color: Colors.white70),
                suffixIcon: keyCtrl.text.isNotEmpty
                    ? IconButton(
                        tooltip: 'Hapus API Key tersimpan',
                        icon: const Icon(Icons.clear, color: Colors.white54, size: 18),
                        onPressed: () async {
                          keyCtrl.clear();
                          await _channel.invokeMethod('saveYtApiKey', {'apiKey': ''});
                          if (mounted) setState(() => _ytApiKey = '');
                        },
                      )
                    : null,
              ),
            ),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx, false),
            child: const Text('Batal', style: TextStyle(color: Colors.white54)),
          ),
          FilledButton.icon(
            onPressed: () => Navigator.pop(ctx, true),
            icon: const Icon(Icons.search, size: 18),
            label: const Text('Cari'),
          ),
        ],
      ),
    );

    if (ok != true) return;
    _ytApiKey = keyCtrl.text.trim();
    final query = qCtrl.text.trim();

    if (_ytApiKey.isEmpty) {
      await _channel.invokeMethod('saveYtApiKey', {'apiKey': ''});
      _showSnack('API Key YouTube wajib diisi');
      return;
    }
    await _channel.invokeMethod('saveYtApiKey', {'apiKey': _ytApiKey});

    if (query.isEmpty) {
      _showSnack('Judul lagu wajib diisi');
      return;
    }

    try {
      final raw = await _channel.invokeMethod<List<dynamic>>('searchYouTube', {
        'query': query,
        'apiKey': _ytApiKey,
      });
      if (!mounted) return;
      final results = raw ?? [];
      if (results.isEmpty) {
        _showSnack('Tidak ada video ditemukan');
        return;
      }

      showModalBottomSheet(
        context: context,
        backgroundColor: const Color(0xFF1A0B2E),
        isScrollControlled: true,
        shape: const RoundedRectangleBorder(
          borderRadius: BorderRadius.vertical(top: Radius.circular(20)),
        ),
        builder: (ctx) => SizedBox(
          height: MediaQuery.of(ctx).size.height * 0.65,
          child: Column(
            children: [
              const Padding(
                padding: EdgeInsets.all(14),
                child: Text('Hasil YouTube', style: TextStyle(color: Colors.white, fontWeight: FontWeight.bold, fontSize: 16)),
              ),
              const Divider(height: 1, color: Colors.white12),
              Expanded(
                child: ListView.separated(
                  itemCount: results.length,
                  separatorBuilder: (_, __) => const Divider(height: 1, color: Colors.white10),
                  itemBuilder: (_, i) {
                    final item = Map<String, dynamic>.from(results[i] as Map);
                    final title = item['title'] as String? ?? '-';
                    final channel = item['channel'] as String? ?? '-';
                    final videoId = item['videoId'] as String? ?? '';
                    return ListTile(
                      leading: const Icon(Icons.play_circle_fill, color: Colors.redAccent),
                      title: Text(title, maxLines: 2, overflow: TextOverflow.ellipsis, style: const TextStyle(color: Colors.white, fontSize: 13)),
                      subtitle: Text(channel, style: const TextStyle(color: Colors.white54, fontSize: 11)),
                      trailing: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          IconButton(
                            tooltip: 'Copy Link',
                            icon: const Icon(Icons.copy, color: Colors.white70, size: 20),
                            onPressed: () {
                              Clipboard.setData(ClipboardData(text: 'https://youtu.be/$videoId'));
                              _showSnack('Link disalin: https://youtu.be/$videoId');
                            },
                          ),
                          IconButton(
                            tooltip: 'Download MP3 (yt-dlp)',
                            icon: const Icon(Icons.download_rounded, color: Color(0xFF00E5FF), size: 22),
                            onPressed: _isDownloadingYt
                                ? null
                                : () async {
                                    Navigator.pop(ctx);
                                    setState(() {
                                      _isDownloadingYt = true;
                                      _ytProgress = 0.0;
                                      _ytStatus = 'Menyiapkan yt-dlp...';
                                    });
                                    _startDownloadProgressPolling();
                                    try {
                                      final dl = await _channel.invokeMapMethod<String, dynamic>('downloadYouTubeAudio', {
                                        'videoId': videoId,
                                        'title': title,
                                      });
                                      if (dl != null && mounted) {
                                        setState(() {
                                          _songTitle = dl['title'] as String? ?? title;
                                          _durationMs = ((dl['duration'] as num?)?.toInt() ?? 1).clamp(1, 99999999);
                                          _positionMs = 0;
                                          _isPlaying = false;
                                        });
                                        _showSnack('Tersimpan di Music/NadaKTV/Instrumental: $_songTitle');
                                      }
                                    } on PlatformException catch (e) {
                                      _showSnack(e.message ?? 'Gagal download via yt-dlp');
                                    } finally {
                                      _stopDownloadProgressPolling();
                                      if (mounted) {
                                        setState(() {
                                          _isDownloadingYt = false;
                                          _ytProgress = 0.0;
                                          _ytStatus = '';
                                        });
                                      }
                                    }
                                  },
                          ),
                        ],
                      ),
                    );
                  },
                ),
              ),
            ],
          ),
        ),
      );
    } on PlatformException catch (e) {
      _showSnack(e.message ?? 'Gagal mencari di YouTube');
    }
  }

  Future<void> _showSavedCollection({int initialTab = 0}) async {
    try {
      final rawInst = await _channel.invokeMethod<List<dynamic>>('listSavedInstrumentals');
      final rawRec = await _channel.invokeMethod<List<dynamic>>('listSavedRecordings');
      if (!mounted) return;

      final instrumentals = (rawInst ?? []).map((e) => Map<String, dynamic>.from(e as Map)).toList();
      final recordings = (rawRec ?? []).map((e) => Map<String, dynamic>.from(e as Map)).toList();

      showModalBottomSheet(
        context: context,
        backgroundColor: const Color(0xFF1A0B2E),
        isScrollControlled: true,
        shape: const RoundedRectangleBorder(
          borderRadius: BorderRadius.vertical(top: Radius.circular(20)),
        ),
        builder: (ctx) => DefaultTabController(
          length: 2,
          initialIndex: initialTab,
          child: SizedBox(
            height: MediaQuery.of(ctx).size.height * 0.6,
            child: Column(
              children: [
                const SizedBox(height: 10),
                const Text(
                  'Koleksi (Music/NadaKTV)',
                  style: TextStyle(color: Colors.white, fontWeight: FontWeight.bold, fontSize: 16),
                ),
                const TabBar(
                  indicatorColor: Color(0xFF00E5FF),
                  labelColor: Color(0xFF00E5FF),
                  unselectedLabelColor: Colors.white54,
                  tabs: [
                    Tab(text: 'Instrumental'),
                    Tab(text: 'Rekaman'),
                  ],
                ),
                Expanded(
                  child: TabBarView(
                    children: [
                      _buildCollectionList(ctx, instrumentals, isRecordingTab: false),
                      _buildCollectionList(ctx, recordings, isRecordingTab: true),
                    ],
                  ),
                ),
              ],
            ),
          ),
        ),
      );
    } on PlatformException catch (e) {
      _showSnack(e.message ?? 'Gagal membuka koleksi');
    }
  }

  Widget _buildCollectionList(
    BuildContext ctx,
    List items, {
    required bool isRecordingTab,
  }) {
    if (items.isEmpty) {
      return Center(
        child: Text(
          isRecordingTab ? 'Belum ada rekaman tersimpan.' : 'Belum ada instrumental tersimpan.',
          style: const TextStyle(color: Colors.white54),
        ),
      );
    }

    return ListView.separated(
      itemCount: items.length,
      separatorBuilder: (_, __) => const Divider(height: 1, color: Colors.white10),
      itemBuilder: (_, i) {
        final f = Map<String, dynamic>.from(items[i] as Map);
        final name = f['name'] as String? ?? '-';
        final path = f['path'] as String? ?? '';
        final kb = (f['sizeKb'] as num?)?.toInt() ?? 0;

        return ListTile(
          leading: Icon(
            isRecordingTab ? Icons.mic : Icons.library_music,
            color: isRecordingTab ? const Color(0xFFE0B0FF) : const Color(0xFF00E5FF),
          ),
          title: Text(name, style: const TextStyle(color: Colors.white, fontSize: 13)),
          subtitle: Text('${(kb / 1024).toStringAsFixed(1)} MB • Music/NadaKTV', style: const TextStyle(color: Colors.white54, fontSize: 11)),
          trailing: IconButton(
            icon: const Icon(Icons.delete_outline, color: Colors.redAccent, size: 20),
            onPressed: () async {
              try {
                await _channel.invokeMethod('deleteSavedFile', {'path': path});
                if (ctx.mounted) Navigator.pop(ctx);
                _showSnack('File dihapus: $name');
                _showSavedCollection(initialTab: isRecordingTab ? 1 : 0);
              } on PlatformException catch (e) {
                _showSnack(e.message ?? 'Gagal menghapus file');
              }
            },
          ),
          onTap: () async {
            Navigator.pop(ctx);
            if (isRecordingTab) {
              try {
                await _channel.invokeMethod('playFileByPath', {'path': path});
              } on PlatformException catch (e) {
                _showSnack(e.message ?? 'Gagal memutar rekaman');
              }
            } else {
              try {
                final loaded = await _channel.invokeMapMethod<String, dynamic>('loadAudioFile', {'path': path});
                if (loaded != null && mounted) {
                  setState(() {
                    _songTitle = loaded['title'] as String? ?? name;
                    _durationMs = ((loaded['duration'] as num?)?.toInt() ?? 1).clamp(1, 99999999);
                    _positionMs = 0;
                    _isPlaying = false;
                  });
                  _showSnack('Dimuat dari Music/NadaKTV/Instrumental!');
                }
              } on PlatformException catch (e) {
                _showSnack(e.message ?? 'Gagal memuat file');
              }
            }
          },
        );
      },
    );
  }

  Future<void> _showMixDialog() async {
    double mVol = 0.65;
    double vVol = 1.6;

    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setDlg) => AlertDialog(
          backgroundColor: const Color(0xFF1A0B2E),
          title: const Text('Mix Karaoke (M4A/AAC)', style: TextStyle(color: Colors.white)),
          content: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text('Volume Musik: ${(mVol * 100).toInt()}%', style: const TextStyle(color: Colors.white70, fontSize: 12)),
              Slider(
                value: mVol,
                min: 0.1,
                max: 1.5,
                onChanged: (v) => setDlg(() => mVol = v),
              ),
              Text('Volume Vokal: ${(vVol * 100).toInt()}%', style: const TextStyle(color: Color(0xFF00E5FF), fontSize: 12)),
              Slider(
                value: vVol,
                min: 0.5,
                max: 3.0,
                activeColor: const Color(0xFF00E5FF),
                onChanged: (v) => setDlg(() => vVol = v),
              ),
              const Text(
                'Tersimpan terkompresi .M4A di Music/NadaKTV/Recordings.',
                style: TextStyle(color: Colors.white54, fontSize: 11),
              ),
            ],
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(ctx, false),
              child: const Text('Batal', style: TextStyle(color: Colors.white54)),
            ),
            FilledButton.icon(
              onPressed: () => Navigator.pop(ctx, true),
              icon: const Icon(Icons.multitrack_audio, size: 18),
              label: const Text('Mix & Simpan'),
            ),
          ],
        ),
      ),
    );

    if (ok != true) return;
    setState(() => _isMixing = true);
    try {
      await _channel.invokeMethod<String>('mixKaraoke', {
        'musicVol': mVol,
        'vocalVol': vVol,
      });
      _showSnack(
        'Mix tersimpan di Music/NadaKTV/Recordings',
        action: SnackBarAction(
          label: 'Buka',
          textColor: const Color(0xFF00E5FF),
          onPressed: () => _showSavedCollection(initialTab: 1),
        ),
      );
    } on PlatformException catch (e) {
      _showSnack(e.message ?? 'Gagal menggabungkan audio');
    } finally {
      if (mounted) setState(() => _isMixing = false);
    }
  }

  Future<void> _showSearchLyricsDialog() async {
    final titleCtrl = TextEditingController();
    final artistCtrl = TextEditingController();

    final submitted = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: const Color(0xFF1A0B2E),
        title: const Text('Cari Lirik Online', style: TextStyle(color: Colors.white)),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            TextField(
              controller: titleCtrl,
              style: const TextStyle(color: Colors.white),
              decoration: const InputDecoration(
                labelText: 'Judul Lagu',
                hintText: 'Contoh: Separuh Aku',
                labelStyle: TextStyle(color: Color(0xFF00E5FF)),
              ),
            ),
            const SizedBox(height: 10),
            TextField(
              controller: artistCtrl,
              style: const TextStyle(color: Colors.white),
              decoration: const InputDecoration(
                labelText: 'Nama Artis (Opsional)',
                hintText: 'Contoh: Noah',
                labelStyle: TextStyle(color: Colors.white70),
              ),
            ),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx, false),
            child: const Text('Batal', style: TextStyle(color: Colors.white54)),
          ),
          FilledButton.icon(
            onPressed: () => Navigator.pop(ctx, true),
            icon: const Icon(Icons.search, size: 18),
            label: const Text('Cari'),
          ),
        ],
      ),
    );

    if (submitted != true) return;
    final title = titleCtrl.text.trim();
    final artist = artistCtrl.text.trim();
    if (title.isEmpty) {
      _showSnack('Judul lagu wajib diisi');
      return;
    }

    setState(() => _isSearchingLrc = true);
    try {
      final rawResults = await _channel.invokeMethod<List<dynamic>>('searchLyricsList', {
        'title': title,
        'artist': artist,
      });
      if (!mounted) return;
      final results = (rawResults ?? []).map((e) => Map<String, dynamic>.from(e as Map)).toList();
      if (results.isEmpty) {
        _showSnack('Tidak ada hasil ditemukan');
        return;
      }

      final dynamic chosenRaw = await showModalBottomSheet(
        context: context,
        backgroundColor: const Color(0xFF1A0B2E),
        isScrollControlled: true,
        shape: const RoundedRectangleBorder(
          borderRadius: BorderRadius.vertical(top: Radius.circular(20)),
        ),
        builder: (ctx) => DraggableScrollableSheet(
          expand: false,
          initialChildSize: 0.6,
          maxChildSize: 0.9,
          builder: (_, ctrl) => Column(
            children: [
              const Padding(
                padding: EdgeInsets.all(14),
                child: Text(
                  'Pilih Lirik yang Benar',
                  style: TextStyle(color: Colors.white, fontWeight: FontWeight.bold, fontSize: 16),
                ),
              ),
              const Divider(height: 1, color: Colors.white12),
              Expanded(
                child: ListView.separated(
                  controller: ctrl,
                  itemCount: results.length,
                  separatorBuilder: (_, __) => const Divider(height: 1, color: Colors.white10),
                  itemBuilder: (_, i) {
                    final item = results[i];
                    final tName = item['trackName'] as String? ?? '-';
                    final aName = item['artistName'] as String? ?? '-';
                    final durSec = (item['duration'] as num?)?.toInt() ?? 0;
                    final hasSynced = item['hasSynced'] as bool? ?? false;
                    final durStr = durSec > 0 ? _formatTime(durSec * 1000) : '--:--';

                    return ListTile(
                      title: Text(tName, style: const TextStyle(color: Colors.white, fontWeight: FontWeight.w600)),
                      subtitle: Text('$aName • $durStr', style: const TextStyle(color: Colors.white70, fontSize: 12)),
                      trailing: Container(
                        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                        decoration: BoxDecoration(
                          color: hasSynced ? const Color(0xFF00E5FF).withValues(alpha: 0.2) : Colors.white12,
                          borderRadius: BorderRadius.circular(8),
                        ),
                        child: Text(
                          hasSynced ? 'LRC' : 'TXT',
                          style: TextStyle(
                            color: hasSynced ? const Color(0xFF00E5FF) : Colors.white70,
                            fontSize: 11,
                            fontWeight: FontWeight.bold,
                          ),
                        ),
                      ),
                      onTap: () => Navigator.pop(ctx, item),
                    );
                  },
                ),
              ),
            ],
          ),
        ),
      );

      if (chosenRaw == null || !mounted) return;
      final chosen = Map<String, dynamic>.from(chosenRaw as Map);

      final applied = await _channel.invokeMapMethod<String, dynamic>('applySelectedLrc', {
        'syncedLyrics': chosen['syncedLyrics'] ?? '',
        'plainLyrics': chosen['plainLyrics'] ?? '',
        'trackName': chosen['trackName'] ?? title,
        'artistName': chosen['artistName'] ?? artist,
      });

      if (applied != null && mounted) {
        final rawList = applied['lines'] as List<dynamic>? ?? [];
        final isSynced = applied['isSynced'] as bool? ?? false;
        final parsed = rawList.map((e) {
          final m = Map<String, dynamic>.from(e as Map);
          return LyricLine((m['timeMs'] as num).toInt(), m['text'] as String);
        }).toList();
        if (parsed.isNotEmpty) {
          setState(() {
            _lyrics = parsed;
            _lyricOffsetMs = 0;
            _lastActiveIndex = -1;
          });
          _showSnack('Disimpan & dimuat (${isSynced ? ".LRC" : "TXT"}): ${chosen['trackName']}');
        }
      }
    } on PlatformException catch (e) {
      _showSnack(e.message ?? 'Gagal mencari lirik online');
    } finally {
      if (mounted) setState(() => _isSearchingLrc = false);
    }
  }

  Future<void> _togglePlayPause() async {
    HapticFeedback.lightImpact();
    try {
      final playing = await _channel.invokeMethod<bool>('playPauseMusic');
      if (playing != null && mounted) setState(() => _isPlaying = playing);
    } on PlatformException catch (e) {
      _showSnack(e.message ?? 'Pilih file MP3 terlebih dahulu');
    }
  }

  Future<void> _toggleRecord() async {
    HapticFeedback.mediumImpact();
    try {
      await _syncMicOptions();
      final res = await _channel.invokeMapMethod<String, dynamic>('toggleRecord');
      if (res != null && mounted) {
        final rec = res['recording'] as bool? ?? false;
        setState(() {
          _isRecording = rec;
          if (!rec) _hasRecording = true;
        });
        if (!rec) {
          _showSnack(
            'Tersimpan (.M4A) di Music/NadaKTV/Recordings',
            action: SnackBarAction(
              label: 'Buka',
              textColor: const Color(0xFF00E5FF),
              onPressed: () => _showSavedCollection(initialTab: 1),
            ),
          );
        }
      }
    } on PlatformException catch (e) {
      _showSnack(e.message ?? 'Gagal mengakses mikrofon');
    }
  }

  String _formatTime(int ms) {
    final totalSec = ms ~/ 1000;
    final m = (totalSec ~/ 60).toString().padLeft(2, '0');
    final s = (totalSec % 60).toString().padLeft(2, '0');
    return '$m:$s';
  }

  void _showAboutDialog() {
    showDialog(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: const Color(0xFF1A0B2E),
        title: const Text('Tentang NadaKTV', style: TextStyle(color: Colors.white)),
        content: SingleChildScrollView(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            mainAxisSize: MainAxisSize.min,
            children: [
              Text(
                'Versi Saat Ini: $appVersionName (Code $appVersionCode)',
                style: const TextStyle(color: Color(0xFF00E5FF), fontSize: 13),
              ),
              const Text('Developer: Mas Tiwul', style: TextStyle(color: Colors.white70, fontSize: 13)),
              const SizedBox(height: 14),
              const Text(
                'Riwayat Versi',
                style: TextStyle(color: Color(0xFFE0B0FF), fontWeight: FontWeight.bold, fontSize: 14),
              ),
              const SizedBox(height: 8),
              ...versionHistory.map(
                (entry) => Padding(
                  padding: const EdgeInsets.only(bottom: 10),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text('v${entry.version}', style: const TextStyle(color: Colors.white, fontWeight: FontWeight.bold, fontSize: 13)),
                      Text(entry.notes, style: const TextStyle(color: Colors.white70, fontSize: 12)),
                    ],
                  ),
                ),
              ),
            ],
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: const Text('Tutup', style: TextStyle(color: Color(0xFF00E5FF))),
          ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final activeIdx = _activeLyricIndex();

    return Scaffold(
      appBar: AppBar(
        backgroundColor: const Color(0xFF1A0B2E),
        title: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            const Text('NadaKTV', style: TextStyle(color: Color(0xFFE0B0FF), fontWeight: FontWeight.bold, fontSize: 18)),
            Text('v$appVersionName', style: const TextStyle(color: Colors.white54, fontSize: 11)),
          ],
        ),
        actions: [
          IconButton(
            icon: const Icon(Icons.library_music, color: Colors.white70),
            tooltip: 'Koleksi Offline',
            onPressed: () => _showSavedCollection(initialTab: 0),
          ),
          IconButton(
            icon: const Icon(Icons.info_outline, color: Color(0xFF00E5FF)),
            tooltip: 'About & Version History',
            onPressed: _showAboutDialog,
          ),
        ],
      ),
      body: Container(
        width: double.infinity,
        decoration: const BoxDecoration(
          gradient: LinearGradient(
            begin: Alignment.topCenter,
            end: Alignment.bottomCenter,
            colors: [Color(0xFF1A0B2E), Color(0xFF090412)],
          ),
        ),
        padding: const EdgeInsets.all(14),
        child: Column(
          children: [
            Text(
              _songTitle,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: const TextStyle(color: Colors.white70, fontSize: 13),
            ),
            const SizedBox(height: 8),
            Wrap(
              spacing: 6,
              runSpacing: 6,
              alignment: WrapAlignment.center,
              children: [
                OutlinedButton.icon(
                  onPressed: _pickAudio,
                  icon: const Icon(Icons.music_note, size: 16),
                  label: const Text('MP3', style: TextStyle(fontSize: 12)),
                ),
                OutlinedButton.icon(
                  onPressed: _pickLrc,
                  icon: const Icon(Icons.lyrics, size: 16),
                  label: const Text('LRC', style: TextStyle(fontSize: 12)),
                ),
                FilledButton.tonalIcon(
                  onPressed: _isSearchingLrc ? null : _showSearchLyricsDialog,
                  icon: _isSearchingLrc
                      ? const SizedBox(width: 14, height: 14, child: CircularProgressIndicator(strokeWidth: 2))
                      : const Icon(Icons.search, size: 16),
                  label: const Text('Lirik', style: TextStyle(fontSize: 12)),
                ),
                FilledButton.icon(
                  style: FilledButton.styleFrom(backgroundColor: const Color(0xFF00E5FF), foregroundColor: Colors.black),
                  onPressed: _openWebVocalRemover,
                  icon: const Icon(Icons.public, size: 16),
                  label: const Text('Web AI', style: TextStyle(fontSize: 12, fontWeight: FontWeight.bold)),
                ),
                FilledButton.icon(
                  style: FilledButton.styleFrom(backgroundColor: Colors.redAccent, foregroundColor: Colors.white),
                  onPressed: _showYouTubeSearchDialog,
                  icon: const Icon(Icons.smart_display, size: 16),
                  label: const Text('Cari YT', style: TextStyle(fontSize: 12, fontWeight: FontWeight.bold)),
                ),
              ],
            ),
            if (_isDownloadingYt)
              Container(
                margin: const EdgeInsets.only(top: 8),
                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                decoration: BoxDecoration(
                  color: const Color(0xFF00E5FF).withValues(alpha: 0.12),
                  borderRadius: BorderRadius.circular(12),
                  border: Border.all(color: const Color(0xFF00E5FF).withValues(alpha: 0.35)),
                ),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      _ytStatus.isNotEmpty ? _ytStatus : 'Mengunduh audio YouTube...',
                      style: const TextStyle(color: Color(0xFF00E5FF), fontSize: 11, fontWeight: FontWeight.w600),
                    ),
                    const SizedBox(height: 5),
                    LinearProgressIndicator(
                      value: _ytProgress > 0 ? _ytProgress.clamp(0.0, 1.0) : null,
                      color: const Color(0xFF00E5FF),
                      backgroundColor: Colors.white12,
                      minHeight: 5,
                    ),
                  ],
                ),
              ),
            const SizedBox(height: 4),
            Row(
              children: [
                const Icon(Icons.volume_up, size: 16, color: Colors.white70),
                const SizedBox(width: 6),
                Text(
                  'Musik ${(_musicGain * 100).toInt()}%',
                  style: const TextStyle(color: Colors.white70, fontSize: 11),
                ),
                Expanded(
                  child: Slider(
                    value: _musicGain,
                    min: 0.0,
                    max: 1.5,
                    activeColor: const Color(0xFFE0B0FF),
                    onChanged: _setMusicGain,
                  ),
                ),
              ],
            ),
            SegmentedButton<String>(
              segments: const [
                ButtonSegment(value: 'auto', label: Text('Otomatis', style: TextStyle(fontSize: 11))),
                ButtonSegment(value: 'speaker', label: Text('Speaker HP', style: TextStyle(fontSize: 11))),
                ButtonSegment(value: 'bluetooth', label: Text('Bluetooth', style: TextStyle(fontSize: 11))),
              ],
              selected: {_audioOutputMode},
              onSelectionChanged: (s) => _setAudioOutputMode(s.first),
            ),
            const SizedBox(height: 4),
            Wrap(
              spacing: 6,
              alignment: WrapAlignment.center,
              children: [
                FilterChip(
                  label: const Text('Live Monitor', style: TextStyle(fontSize: 11)),
                  selected: _liveMonitor,
                  selectedColor: const Color(0xFF00E5FF).withValues(alpha: 0.3),
                  onSelected: _isRecording ? null : (v) { HapticFeedback.selectionClick(); setState(() => _liveMonitor = v); _syncMicOptions(); },
                ),
                FilterChip(
                  label: const Text('Noise Cut', style: TextStyle(fontSize: 11)),
                  selected: _noiseCut,
                  onSelected: _isRecording ? null : (v) { HapticFeedback.selectionClick(); setState(() => _noiseCut = v); _syncMicOptions(); },
                ),
                FilterChip(
                  label: const Text('Echo Cancel', style: TextStyle(fontSize: 11)),
                  selected: _echoCancel,
                  onSelected: _isRecording ? null : (v) { HapticFeedback.selectionClick(); setState(() => _echoCancel = v); _syncMicOptions(); },
                ),
                FilterChip(
                  label: const Text('Reverb', style: TextStyle(fontSize: 11)),
                  selected: _reverb,
                  onSelected: _isRecording ? null : (v) { HapticFeedback.selectionClick(); setState(() => _reverb = v); _syncMicOptions(); },
                ),
              ],
            ),
            AnimatedSize(
              duration: const Duration(milliseconds: 220),
              curve: Curves.easeOutCubic,
              child: _isRecording
                  ? Padding(
                      padding: const EdgeInsets.only(top: 6),
                      child: LinearProgressIndicator(
                        value: _micLevel,
                        color: const Color(0xFF00E5FF),
                        backgroundColor: Colors.white12,
                        minHeight: 5,
                      ),
                    )
                  : const SizedBox.shrink(),
            ),
            const SizedBox(height: 6),
            Expanded(
              child: Container(
                width: double.infinity,
                padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
                decoration: BoxDecoration(
                  color: Colors.white.withValues(alpha: 0.05),
                  borderRadius: BorderRadius.circular(16),
                ),
                child: Column(
                  children: [
                    Row(
                      mainAxisAlignment: MainAxisAlignment.end,
                      children: [
                        Text(
                          'Sync: ${(_lyricOffsetMs / 1000).toStringAsFixed(1)}s',
                          style: const TextStyle(color: Colors.white54, fontSize: 11),
                        ),
                        IconButton(
                          icon: const Icon(Icons.remove_circle_outline, size: 18, color: Colors.white70),
                          onPressed: () => setState(() => _lyricOffsetMs -= 500),
                        ),
                        IconButton(
                          icon: const Icon(Icons.add_circle_outline, size: 18, color: Colors.white70),
                          onPressed: () => setState(() => _lyricOffsetMs += 500),
                        ),
                      ],
                    ),
                    Expanded(
                      child: ListView.builder(
                        controller: _scrollController,
                        itemCount: _lyrics.length,
                        itemBuilder: (ctx, idx) {
                          final isCurrent = idx == activeIdx;
                          final progress = isCurrent ? _activeLineProgress(idx) : 0.0;
                          return Padding(
                            padding: const EdgeInsets.symmetric(vertical: 8),
                            child: AnimatedScale(
                              scale: isCurrent ? 1.06 : 0.96,
                              duration: const Duration(milliseconds: 280),
                              curve: Curves.easeOutCubic,
                              child: AnimatedOpacity(
                                opacity: isCurrent ? 1.0 : 0.42,
                                duration: const Duration(milliseconds: 280),
                                child: isCurrent
                                    ? ShaderMask(
                                        blendMode: BlendMode.srcIn,
                                        shaderCallback: (bounds) => LinearGradient(
                                          begin: Alignment.centerLeft,
                                          end: Alignment.centerRight,
                                          stops: [
                                            (progress - 0.02).clamp(0.0, 1.0),
                                            (progress + 0.02).clamp(0.0, 1.0),
                                          ],
                                          colors: const [Color(0xFF00E5FF), Colors.white],
                                        ).createShader(bounds),
                                        child: Text(
                                          _lyrics[idx].text,
                                          textAlign: TextAlign.center,
                                          style: const TextStyle(
                                            fontSize: 22,
                                            fontWeight: FontWeight.bold,
                                            color: Colors.white,
                                          ),
                                        ),
                                      )
                                    : Text(
                                        _lyrics[idx].text,
                                        textAlign: TextAlign.center,
                                        style: const TextStyle(
                                          color: Colors.white,
                                          fontSize: 16,
                                          fontWeight: FontWeight.normal,
                                        ),
                                      ),
                              ),
                            ),
                          );
                        },
                      ),
                    ),
                  ],
                ),
              ),
            ),
            AnimatedSwitcher(
              duration: const Duration(milliseconds: 240),
              child: _isPreviewPlaying
                  ? Container(
                      key: const ValueKey('preview_bar'),
                      margin: const EdgeInsets.only(top: 6),
                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
                      decoration: BoxDecoration(
                        color: const Color(0xFF00897B).withValues(alpha: 0.25),
                        borderRadius: BorderRadius.circular(12),
                        border: Border.all(color: const Color(0xFF00E5FF).withValues(alpha: 0.4)),
                      ),
                      child: Row(
                        children: [
                          const Icon(Icons.graphic_eq, color: Color(0xFF00E5FF), size: 18),
                          const SizedBox(width: 8),
                          Expanded(
                            child: Text(
                              'Memutar: $_previewName',
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: const TextStyle(color: Colors.white, fontSize: 12),
                            ),
                          ),
                          TextButton.icon(
                            onPressed: _stopPreview,
                            icon: const Icon(Icons.stop, color: Colors.redAccent, size: 18),
                            label: const Text('Stop', style: TextStyle(color: Colors.redAccent, fontWeight: FontWeight.bold)),
                          ),
                        ],
                      ),
                    )
                  : const SizedBox.shrink(),
            ),
            const SizedBox(height: 4),
            Slider(
              value: _positionMs.toDouble().clamp(0, _durationMs.toDouble()),
              min: 0,
              max: _durationMs.toDouble(),
              onChanged: (val) async {
                setState(() => _positionMs = val.toInt());
                await _channel.invokeMethod('seekMusic', {'positionMs': val.toInt()});
              },
            ),
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 8),
              child: Row(
                mainAxisAlignment: MainAxisAlignment.spaceBetween,
                children: [
                  Text(_formatTime(_positionMs), style: const TextStyle(color: Colors.white54, fontSize: 12)),
                  Text(_formatTime(_durationMs), style: const TextStyle(color: Colors.white54, fontSize: 12)),
                ],
              ),
            ),
            const SizedBox(height: 8),
            Row(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                FloatingActionButton(
                  heroTag: 'play',
                  backgroundColor: const Color(0xFF7C4DFF),
                  onPressed: _togglePlayPause,
                  child: Icon(_isPlaying ? Icons.pause : Icons.play_arrow, color: Colors.white),
                ),
                const SizedBox(width: 14),
                FloatingActionButton(
                  heroTag: 'rec',
                  backgroundColor: _isRecording ? Colors.red : const Color(0xFF2E2E3E),
                  onPressed: _toggleRecord,
                  child: Icon(_isRecording ? Icons.stop : Icons.mic, color: Colors.white),
                ),
                const SizedBox(width: 14),
                FloatingActionButton(
                  heroTag: 'mix',
                  backgroundColor: _hasRecording ? const Color(0xFFFF6D00) : const Color(0xFF1E1E28),
                  onPressed: (_hasRecording && !_isMixing) ? _showMixDialog : null,
                  child: _isMixing
                      ? const SizedBox(
                          width: 22,
                          height: 22,
                          child: CircularProgressIndicator(color: Colors.white, strokeWidth: 2),
                        )
                      : const Icon(Icons.multitrack_audio, color: Colors.white),
                ),
                const SizedBox(width: 14),
                FloatingActionButton(
                  heroTag: 'collection_rec',
                  backgroundColor: const Color(0xFF00897B),
                  onPressed: () => _showSavedCollection(initialTab: 1),
                  child: const Icon(Icons.folder_special, color: Colors.white),
                ),
              ],
            ),
            const SizedBox(height: 6),
          ],
        ),
      ),
    );
  }
}
