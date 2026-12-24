import 'dart:convert';
import 'package:firebase_auth/firebase_auth.dart';
import 'package:firebase_core/firebase_core.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:lucide_icons_flutter/lucide_icons.dart';
import 'package:shimmer/shimmer.dart';
import 'chat/voice_controller.dart';
import 'core/api_client.dart';
import 'core/theme.dart';
import 'firebase_options.dart';
import 'group/group_order_screen.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  await Firebase.initializeApp(options: DefaultFirebaseOptions.web);
  runApp(const TwiggyGenieApp());
}

class TwiggyGenieApp extends StatelessWidget {
  const TwiggyGenieApp({super.key});

  @override
  Widget build(BuildContext context) {
    final sharedApi = TwiggyApiClient();
    return MaterialApp(
      title: 'Twiggy Genie',
      debugShowCheckedModeBanner: false,
      theme: TwiggyTheme.dark(),
      onGenerateRoute: (settings) {
        final name = settings.name ?? '/';
        if (name.startsWith('/group/')) {
          final groupId = name.substring('/group/'.length);
          return MaterialPageRoute(builder: (_) => GroupOrderScreen(groupId: groupId, api: sharedApi));
        }
        return MaterialPageRoute(builder: (_) => const TwiggyWorkspaceScreen());
      },
    );
  }
}

class _ChatEntry {
  final bool isUser;
  String text;
  final List<Map<String, dynamic>> toolTraces;
  _ChatEntry({required this.isUser, required this.text, List<Map<String, dynamic>>? traces})
      : toolTraces = traces ?? [];
}

class TwiggyWorkspaceScreen extends StatefulWidget {
  const TwiggyWorkspaceScreen({super.key});

  @override
  State<TwiggyWorkspaceScreen> createState() => _TwiggyWorkspaceScreenState();
}

class _TwiggyWorkspaceScreenState extends State<TwiggyWorkspaceScreen> {
  final TwiggyApiClient _api = TwiggyApiClient();
  final VoiceController _voice = VoiceController();
  final TextEditingController _inputCtrl = TextEditingController();
  final ScrollController _scrollCtrl = ScrollController();

  final List<_ChatEntry> _messages = [];
  Map<String, dynamic> _cart = {'items': [], 'subtotal_rupees': 0};
  List<dynamic> _orders = [];
  Map<String, dynamic> _context = {};

  String _city = 'Bengaluru';
  String _diet = 'veg';
  final Set<String> _allergens = {'peanut'};
  int _budget = 500;
  String? _sessionId;
  bool _initializing = true;
  bool _streaming = false;

  static const _cities = ['Bengaluru', 'Mumbai', 'Delhi', 'Hyderabad', 'Pune', 'Chennai'];
  static const _diets = ['veg', 'jain', 'eggetarian', 'nonveg'];
  static const _allAllergens = ['peanut', 'tree_nut', 'dairy', 'egg', 'soy', 'gluten', 'shellfish'];

  @override
  void initState() {
    super.initState();
    _voice.addListener(() => setState(() {}));
    _bootstrap();
  }

  Future<void> _bootstrap() async {
    setState(() => _initializing = true);
    try {
      await _api.mintSessionToken(
        diet: _diet,
        allergens: _allergens.toList(),
        city: _city,
        budget: _budget,
      );
      final ctx = await _api.getContext();
      final cart = await _api.getCart();
      final orders = await _api.listOrders();
      setState(() {
        _context = ctx;
        _cart = cart;
        _orders = orders;
        _initializing = false;
      });
    } catch (_) {
      setState(() => _initializing = false);
    }
  }

  Future<void> _sendMessage(String text) async {
    final trimmed = text.trim();
    if (trimmed.isEmpty || _streaming) return;
    _inputCtrl.clear();

    final assistant = _ChatEntry(isUser: false, text: '');
    setState(() {
      _messages.add(_ChatEntry(isUser: true, text: trimmed));
      _messages.add(assistant);
      _streaming = true;
    });
    _scrollToBottom();

    try {
      await for (final evt in _api.streamChat(trimmed, sessionId: _sessionId)) {
        if (evt.event == 'text_delta') {
          setState(() => assistant.text += (evt.data['delta'] ?? '').toString());
        } else if (evt.event == 'tool_call') {
          setState(() => assistant.toolTraces.add(Map<String, dynamic>.from(evt.data)));
        } else if (evt.event == 'tool_result') {
          setState(() {
            final idx = assistant.toolTraces.indexWhere((t) => t['id'] == evt.data['id']);
            if (idx >= 0) {
              assistant.toolTraces[idx]['status'] = 'done';
              assistant.toolTraces[idx]['result'] = evt.data['result'];
              assistant.toolTraces[idx]['duration_ms'] = evt.data['duration_ms'];
            }
          });
        } else if (evt.event == 'cart_sync') {
          setState(() => _cart = evt.data);
        } else if (evt.event == 'done') {
          _sessionId = evt.data['session_id']?.toString() ?? _sessionId;
        }
        _scrollToBottom();
      }
      final orders = await _api.listOrders();
      setState(() => _orders = orders);
      await _voice.speak(assistant.text);
    } catch (e) {
      setState(() => assistant.text = 'Connection error: $e');
    } finally {
      setState(() => _streaming = false);
    }
  }

  void _scrollToBottom() {
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (_scrollCtrl.hasClients) {
        _scrollCtrl.animateTo(
          _scrollCtrl.position.maxScrollExtent,
          duration: const Duration(milliseconds: 250),
          curve: Curves.easeOut,
        );
      }
    });
  }

  Future<void> _signInWithGoogle() async {
    try {
      final cred = await FirebaseAuth.instance.signInWithPopup(GoogleAuthProvider());
      final idToken = await cred.user?.getIdToken();
      if (idToken != null) {
        _api.bearerToken = idToken;
        if (mounted) {
          ScaffoldMessenger.of(context).showSnackBar(
            SnackBar(content: Text('Signed in with Firebase as ${cred.user?.email ?? "user"}')),
          );
        }
      }
    } catch (e) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text('Enable Google Sign-In in Firebase Console Auth: $e')),
        );
      }
    }
  }

  void _copyMcpToken() {
    final tok = _api.bearerToken ?? '';
    if (tok.isEmpty) return;
    Clipboard.setData(ClipboardData(text: tok));
    ScaffoldMessenger.of(context).showSnackBar(
      const SnackBar(content: Text('Personal MCP Bearer token copied to clipboard')),
    );
  }

  Future<void> _createGroupOrder() async {
    final restId = (_cart['restaurant_id'] ?? 'R001').toString();
    try {
      final res = await _api.createGroupOrder(restId);
      final sharePath = res['share_path']?.toString() ?? '';
      await Clipboard.setData(ClipboardData(text: sharePath));
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text('Group order created for $restId. Share path copied: $sharePath')),
        );
      }
    } catch (e) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('Group order error: $e')));
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final isWide = MediaQuery.of(context).size.width >= 768;
    return Scaffold(
      appBar: AppBar(
        backgroundColor: TwiggyTheme.bg,
        surfaceTintColor: Colors.transparent,
        title: Row(
          children: [
            const Icon(LucideIcons.flame, color: TwiggyTheme.primary, size: 22),
            const SizedBox(width: 8),
            const Text('TWIGGY GENIE', style: TextStyle(fontWeight: FontWeight.w700, letterSpacing: 1.2)),
            const SizedBox(width: 12),
            if (_context['weatherCondition'] != null)
              Container(
                padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                decoration: BoxDecoration(
                  color: TwiggyTheme.surface,
                  borderRadius: BorderRadius.circular(8),
                  border: Border.all(color: TwiggyTheme.gold.withValues(alpha: 0.4)),
                ),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    const Icon(LucideIcons.cloudSun, color: TwiggyTheme.gold, size: 14),
                    const SizedBox(width: 6),
                    Text(
                      '$_city • ${_context['tempC']}°C • ${_context['mealSlot']}',
                      style: TwiggyTheme.mono(size: 11, color: TwiggyTheme.gold),
                    ),
                  ],
                ),
              ),
          ],
        ),
        actions: [
          TextButton.icon(
            onPressed: _signInWithGoogle,
            icon: const Icon(LucideIcons.logIn, size: 16, color: TwiggyTheme.muted),
            label: Text(
              FirebaseAuth.instance.currentUser?.displayName ?? 'Sign In',
              style: const TextStyle(color: TwiggyTheme.muted),
            ),
          ),
          TextButton.icon(
            onPressed: _createGroupOrder,
            icon: const Icon(LucideIcons.users, size: 16, color: TwiggyTheme.muted),
            label: const Text('Group Link', style: TextStyle(color: TwiggyTheme.muted)),
          ),
          TextButton.icon(
            onPressed: _copyMcpToken,
            icon: const Icon(LucideIcons.keyRound, size: 16, color: TwiggyTheme.gold),
            label: const Text('Copy MCP Token', style: TextStyle(color: TwiggyTheme.gold)),
          ),
          const SizedBox(width: 12),
        ],
      ),
      body: Center(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 1280),
          child: Padding(
            padding: const EdgeInsets.all(16),
            child: _initializing
                ? _buildShimmerSkeleton()
                : isWide
                    ? Row(
                        children: [
                          Expanded(flex: 65, child: _buildChatTheater()),
                          const SizedBox(width: 16),
                          Expanded(flex: 35, child: _buildSidebar()),
                        ],
                      )
                    : _buildChatTheater(),
          ),
        ),
      ),
    );
  }

  Widget _buildShimmerSkeleton() {
    return Shimmer.fromColors(
      baseColor: TwiggyTheme.surface,
      highlightColor: const Color(0xFF333333),
      child: Column(
        children: List.generate(
          4,
          (_) => Container(
            height: 72,
            margin: const EdgeInsets.only(bottom: 12),
            decoration: BoxDecoration(color: TwiggyTheme.surface, borderRadius: BorderRadius.circular(8)),
          ),
        ),
      ),
    );
  }

  Widget _buildChatTheater() {
    final chips = (_context['quickPrompts'] as List<dynamic>?)?.cast<String>() ??
        ['Order spicy veg under 300 in 30 mins', 'Bhai kuch veg dinner mangwa de'];
    return Column(
      children: [
        if (_messages.isEmpty)
          Padding(
            padding: const EdgeInsets.only(bottom: 12),
            child: Wrap(
              spacing: 8,
              runSpacing: 8,
              children: chips
                  .map((c) => ActionChip(
                        backgroundColor: TwiggyTheme.surface,
                        avatar: const Icon(LucideIcons.sparkles, size: 14, color: TwiggyTheme.gold),
                        label: Text(c, style: const TextStyle(fontSize: 13)),
                        onPressed: () => _sendMessage(c),
                      ))
                  .toList(),
            ),
          ),
        Expanded(
          child: ListView.builder(
            controller: _scrollCtrl,
            itemCount: _messages.length,
            itemBuilder: (_, i) => _buildMessageCard(_messages[i]),
          ),
        ),
        const SizedBox(height: 12),
        _buildComposer(),
      ],
    );
  }

  Widget _buildMessageCard(_ChatEntry entry) {
    return Align(
      alignment: entry.isUser ? Alignment.centerRight : Alignment.centerLeft,
      child: Container(
        margin: const EdgeInsets.only(bottom: 12),
        padding: const EdgeInsets.all(14),
        constraints: const BoxConstraints(maxWidth: 640),
        decoration: BoxDecoration(
          color: entry.isUser ? TwiggyTheme.primary.withValues(alpha: 0.18) : TwiggyTheme.surface,
          borderRadius: BorderRadius.circular(8),
          border: Border.all(
            color: entry.isUser ? TwiggyTheme.primary.withValues(alpha: 0.5) : TwiggyTheme.muted.withValues(alpha: 0.15),
          ),
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            for (final tr in entry.toolTraces)
              Container(
                margin: const EdgeInsets.only(bottom: 8),
                padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                decoration: BoxDecoration(
                  color: TwiggyTheme.surfaceAlt,
                  borderRadius: BorderRadius.circular(6),
                  border: Border.all(color: TwiggyTheme.purple.withValues(alpha: 0.6)),
                ),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Icon(
                      tr['status'] == 'done' ? LucideIcons.check : LucideIcons.terminal,
                      size: 13,
                      color: TwiggyTheme.gold,
                    ),
                    const SizedBox(width: 6),
                    Flexible(
                      child: Text(
                        '${tr['tool']}(${jsonEncode(tr['args'])}) ${tr['duration_ms'] != null ? "• ${tr['duration_ms']}ms" : ""}',
                        style: TwiggyTheme.mono(size: 11, color: TwiggyTheme.muted),
                        overflow: TextOverflow.ellipsis,
                      ),
                    ),
                  ],
                ),
              ),
            Text(
              entry.text.isEmpty && _streaming ? 'Thinking...' : entry.text,
              style: const TextStyle(fontSize: 15, height: 1.55),
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildComposer() {
    return Row(
      children: [
        IconButton(
          tooltip: 'Toggle Voice Language (${_voice.localeId})',
          onPressed: _voice.toggleLocale,
          icon: Text(_voice.localeId == 'en-IN' ? 'EN' : 'HI', style: TwiggyTheme.mono(size: 11, color: TwiggyTheme.gold)),
        ),
        IconButton(
          tooltip: 'Voice Input (${_voice.localeId})',
          onPressed: () => _voice.toggleListen(onFinal: _sendMessage),
          icon: Icon(
            _voice.listening ? LucideIcons.micOff : LucideIcons.mic,
            color: _voice.listening ? TwiggyTheme.primary : TwiggyTheme.muted,
          ),
        ),
        IconButton(
          tooltip: 'Toggle Voice Output (TTS)',
          onPressed: _voice.toggleAutoSpeak,
          icon: Icon(
            _voice.autoSpeak ? LucideIcons.volume2 : LucideIcons.volumeX,
            color: _voice.autoSpeak ? TwiggyTheme.gold : TwiggyTheme.muted,
          ),
        ),
        Expanded(
          child: TextField(
            controller: _inputCtrl,
            onSubmitted: _sendMessage,
            decoration: InputDecoration(
              hintText: _voice.listening
                  ? (_voice.liveTranscript.isEmpty ? 'Listening (${_voice.localeId})...' : _voice.liveTranscript)
                  : 'Order in English or Hinglish...',
            ),
          ),
        ),
        const SizedBox(width: 8),
        ElevatedButton.icon(
          onPressed: _streaming ? null : () => _sendMessage(_inputCtrl.text),
          icon: const Icon(LucideIcons.send, size: 16),
          label: const Text('Send'),
        ),
      ],
    );
  }

  Widget _buildSidebar() {
    final items = (_cart['items'] as List<dynamic>?) ?? [];
    return ListView(
      children: [
        Card(
          child: Padding(
            padding: const EdgeInsets.all(14),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    const Icon(LucideIcons.slidersHorizontal, size: 16, color: TwiggyTheme.gold),
                    const SizedBox(width: 8),
                    const Text('Profile & Guardrails', style: TextStyle(fontWeight: FontWeight.w700)),
                    const Spacer(),
                    TextButton(onPressed: _bootstrap, child: const Text('Apply')),
                  ],
                ),
                const SizedBox(height: 8),
                DropdownButtonFormField<String>(
                  initialValue: _city,
                  decoration: const InputDecoration(labelText: 'City', isDense: true),
                  items: _cities.map((c) => DropdownMenuItem(value: c, child: Text(c))).toList(),
                  onChanged: (v) => setState(() => _city = v ?? _city),
                ),
                const SizedBox(height: 8),
                DropdownButtonFormField<String>(
                  initialValue: _diet,
                  decoration: const InputDecoration(labelText: 'Diet', isDense: true),
                  items: _diets.map((d) => DropdownMenuItem(value: d, child: Text(d.toUpperCase()))).toList(),
                  onChanged: (v) => setState(() => _diet = v ?? _diet),
                ),
                const SizedBox(height: 10),
                Wrap(
                  spacing: 6,
                  runSpacing: 6,
                  children: _allAllergens
                      .map((a) => FilterChip(
                            label: Text(a, style: TwiggyTheme.mono(size: 11)),
                            selected: _allergens.contains(a),
                            selectedColor: TwiggyTheme.primary.withValues(alpha: 0.3),
                            onSelected: (sel) => setState(() => sel ? _allergens.add(a) : _allergens.remove(a)),
                          ))
                      .toList(),
                ),
              ],
            ),
          ),
        ),
        const SizedBox(height: 12),
        Card(
          child: Padding(
            padding: const EdgeInsets.all(14),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    const Icon(LucideIcons.shoppingBag, size: 16, color: TwiggyTheme.primary),
                    const SizedBox(width: 8),
                    const Text('Live Cart', style: TextStyle(fontWeight: FontWeight.w700)),
                    const Spacer(),
                    Text('Rs.${_cart['subtotal_rupees'] ?? 0}', style: TwiggyTheme.mono(size: 13, color: TwiggyTheme.gold)),
                  ],
                ),
                const SizedBox(height: 8),
                if (items.isEmpty)
                  Text('Cart is empty. Ask Genie to add dishes.', style: TextStyle(color: TwiggyTheme.muted.withValues(alpha: 0.7)))
                else
                  ...items.map((it) => ListTile(
                        dense: true,
                        contentPadding: EdgeInsets.zero,
                        title: Text('${it['dishName']} x${it['quantity']}'),
                        trailing: Text('Rs.${it['unitPrice']}', style: TwiggyTheme.mono(size: 12)),
                      )),
              ],
            ),
          ),
        ),
        if (_orders.isNotEmpty) ...[
          const SizedBox(height: 12),
          Card(
            child: Padding(
              padding: const EdgeInsets.all(14),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  const Row(
                    children: [
                      Icon(LucideIcons.truck, size: 16, color: TwiggyTheme.gold),
                      SizedBox(width: 8),
                      Text('Active Orders', style: TextStyle(fontWeight: FontWeight.w700)),
                    ],
                  ),
                  const SizedBox(height: 8),
                  ..._orders.take(3).map((o) => ListTile(
                        dense: true,
                        contentPadding: EdgeInsets.zero,
                        title: Text('${o['restaurant_name']} (${o['order_id']})'),
                        subtitle: Text('${o['status']} • ETA ${o['remaining_eta_minutes']} min', style: TwiggyTheme.mono(size: 11, color: TwiggyTheme.gold)),
                        trailing: Text('Rs.${o['total_rupees']}', style: TwiggyTheme.mono(size: 12)),
                      )),
                ],
              ),
            ),
          ),
        ],
      ],
    );
  }
}
