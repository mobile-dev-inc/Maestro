import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

/// Exercises taps on actions in the native iOS share sheet.
class ShareSheetScreen extends StatefulWidget {
  const ShareSheetScreen({super.key});

  @override
  State<ShareSheetScreen> createState() => _ShareSheetScreenState();
}

class _ShareSheetScreenState extends State<ShareSheetScreen> {
  static const _channel = MethodChannel('com.example.demo_app/share_sheet');
  String _result = 'Nothing shared';

  Future<void> _share() async {
    setState(() => _result = 'Nothing shared');
    final result = await _channel.invokeMethod<String>('showShareSheet');
    if (!mounted) return;
    setState(() => _result = result ?? 'Share cancelled');
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Share Sheet')),
      body: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          children: [
            ElevatedButton(
              onPressed: _share,
              child: const Text('Share link'),
            ),
            Text(_result),
          ],
        ),
      ),
    );
  }
}
