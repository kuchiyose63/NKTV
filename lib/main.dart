import 'package:flutter/material.dart';

void main() {
  runApp(const NadaKtvApp());
}

class VersionEntry {
  final String version;
  final String notes;
  const VersionEntry(this.version, this.notes);
}

const String appVersionName = String.fromEnvironment('APP_VERSION', defaultValue: '1.0.0');
const String appVersionCode = String.fromEnvironment('APP_CODE', defaultValue: '1');

const List<VersionEntry> versionHistory = [
  VersionEntry(
    '1.0.0',
    'Kerangka awal Flutter NadaKTV, adaptive icon, menu About & Version History, serta auto-release GitHub Actions.',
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

class NadaKtvHome extends StatelessWidget {
  const NadaKtvHome({super.key});

  void _showAboutDialog(BuildContext context) {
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
              const Text(
                'Developer: Mas Tiwul',
                style: TextStyle(color: Colors.white70, fontSize: 13),
              ),
              const SizedBox(height: 14),
              const Text(
                'Riwayat Versi',
                style: TextStyle(
                  color: Color(0xFFE0B0FF),
                  fontWeight: FontWeight.bold,
                  fontSize: 14,
                ),
              ),
              const SizedBox(height: 8),
              ...versionHistory.map(
                (entry) => Padding(
                  padding: const EdgeInsets.only(bottom: 10),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        'v${entry.version}',
                        style: const TextStyle(
                          color: Colors.white,
                          fontWeight: FontWeight.bold,
                          fontSize: 13,
                        ),
                      ),
                      Text(
                        entry.notes,
                        style: const TextStyle(color: Colors.white70, fontSize: 12),
                      ),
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
    return Scaffold(
      appBar: AppBar(
        backgroundColor: const Color(0xFF1A0B2E),
        title: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            const Text(
              'NadaKTV',
              style: TextStyle(
                color: Color(0xFFE0B0FF),
                fontWeight: FontWeight.bold,
                fontSize: 18,
              ),
            ),
            Text(
              'v$appVersionName',
              style: const TextStyle(color: Colors.white54, fontSize: 11),
            ),
          ],
        ),
        actions: [
          IconButton(
            icon: const Icon(Icons.info_outline, color: Color(0xFF00E5FF)),
            tooltip: 'About & Version History',
            onPressed: () => _showAboutDialog(context),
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
        padding: const EdgeInsets.all(20),
        child: Column(
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            const Icon(Icons.mic, color: Color(0xFF00E5FF), size: 64),
            const SizedBox(height: 16),
            const Text(
              'Tahap 1 Flutter Siap!',
              style: TextStyle(
                color: Colors.white,
                fontSize: 22,
                fontWeight: FontWeight.bold,
              ),
            ),
            const SizedBox(height: 8),
            const Text(
              'Kerangka Flutter, adaptive icon, auto-versioning, dan menu About sudah terpasang.',
              textAlign: TextAlign.center,
              style: TextStyle(color: Colors.white70, fontSize: 14),
            ),
            const SizedBox(height: 24),
            Container(
              width: double.infinity,
              padding: const EdgeInsets.all(16),
              decoration: BoxDecoration(
                color: Colors.white.withValues(alpha: 0.06),
                borderRadius: BorderRadius.circular(16),
              ),
              child: const Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    'Langkah Berikutnya (Tahap 2):',
                    style: TextStyle(
                      color: Color(0xFF00E5FF),
                      fontWeight: FontWeight.bold,
                    ),
                  ),
                  SizedBox(height: 6),
                  Text('• Pemutar MP3 & Lirik LRC berjalan', style: TextStyle(color: Colors.white70, fontSize: 13)),
                  Text('• Rekam mic HP tanpa earphone (AEC + Noise Cut via MethodChannel Kotlin)', style: TextStyle(color: Colors.white70, fontSize: 13)),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }
}
