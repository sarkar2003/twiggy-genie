import 'dart:async';
import 'dart:convert';
import 'package:firebase_auth/firebase_auth.dart';
import 'package:firebase_core/firebase_core.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:lucide_icons_flutter/lucide_icons.dart';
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

  StreamSubscription<User?>? _authSub;
  User? _firebaseUser;

  final List<_ChatEntry> _messages = [
    _ChatEntry(
      isUser: false,
      text: 'Welcome to Twiggy Genie. Tell me what you feel like eating (in English or Hinglish, by text or voice), '
          'and I will search restaurants, enforce your diet and allergen guardrails, preview your order, and track delivery.',
    ),
  ];
  Map<String, dynamic> _cart = {'items': [], 'subtotal_rupees': 0};
  List<dynamic> _orders = [];
  Map<String, dynamic> _context = {};

  String _city = 'Bengaluru';
  String _diet = 'veg';
  final Set<String> _allergens = {'peanut'};
  int _budget = 500;
  String? _sessionId;
  bool _connecting = true;
  String? _connectionError;
  bool _streaming = false;

  static const _cities = ['Bengaluru', 'Mumbai', 'Delhi', 'Hyderabad', 'Pune', 'Chennai'];
  static const _diets = ['veg', 'jain', 'eggetarian', 'nonveg'];
  static const _allAllergens = ['peanut', 'tree_nut', 'dairy', 'egg', 'soy', 'gluten', 'shellfish'];

  @override
  void initState() {
    super.initState();
    _voice.addListener(() {
      if (mounted) setState(() {});
    });
    _firebaseUser = FirebaseAuth.instance.currentUser;
    _authSub = FirebaseAuth.instance.authStateChanges().listen((u) async {
      if (!mounted) return;
      setState(() => _firebaseUser = u);
      if (u != null) {
        final idToken = await u.getIdToken();
        if (idToken != null) {
          _api.bearerToken = idToken;
          await _refreshData();
        }
      }
    });
    _bootstrap();
  }

  @override
  void dispose() {
    _authSub?.cancel();
    _inputCtrl.dispose();
    _scrollCtrl.dispose();
    super.dispose();
  }

  /// Connects in the background without blocking the chat UI behind a fullscreen shimmer.
  Future<void> _bootstrap() async {
    setState(() {
      _connecting = true;
      _connectionError = null;
    });
    try {
      if (_firebaseUser != null) {
        final idTok = await _firebaseUser!.getIdToken();
        if (idTok != null) {
          _api.bearerToken = idTok;
        }
      }
      if (_api.bearerToken == null || _firebaseUser == null) {
        await _api.mintSessionToken(
          diet: _diet,
          allergens: _allergens.toList(),
          city: _city,
          budget: _budget,
        );
      }
      await _refreshData();
      if (mounted) setState(() => _connecting = false);
    } catch (e) {
      if (mounted) {
        setState(() {
          _connecting = false;
          _connectionError = 'Backend warming up or unreachable ($e). Tap Retry or send a message.';
        });
      }
    }
  }

  Future<void> _refreshData() async {
    final results = await Future.wait([
      _api.getContext().catchError((_) => <String, dynamic>{}),
      _api.getCart().catchError((_) => <String, dynamic>{'items': [], 'subtotal_rupees': 0}),
      _api.listOrders().catchError((_) => <dynamic>[]),
    ]);
    if (!mounted) return;
    setState(() {
      _context = results[0] as Map<String, dynamic>;
      _cart = results[1] as Map<String, dynamic>;
      _orders = results[2] as List<dynamic>;
    });
  }

  Future<void> _sendMessage(String text) async {
    final trimmed = text.trim();
    if (trimmed.isEmpty || _streaming) return;
    _inputCtrl.clear();

    if (_api.bearerToken == null) {
      await _bootstrap();
    }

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
        } else if (evt.event == 'error') {
          setState(() => assistant.text = 'Error: ${evt.data['message'] ?? evt.data}');
        } else if (evt.event == 'done') {
          _sessionId = evt.data['session_id']?.toString() ?? _sessionId;
        }
        _scrollToBottom();
      }
      if (assistant.text.isEmpty) {
        setState(() => assistant.text = 'No response received from Genie. Please try again.');
      }
      final orders = await _api.listOrders().catchError((_) => _orders);
      if (mounted) setState(() => _orders = orders);
      await _voice.speak(assistant.text);
    } catch (e) {
      if (mounted) setState(() => assistant.text = 'Connection error: $e');
    } finally {
      if (mounted) setState(() => _streaming = false);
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

  Future<void> _openAuthDialog() async {
    final emailCtrl = TextEditingController();
    final passCtrl = TextEditingController();
    String? errorMsg;
    bool busy = false;

    await showDialog<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setDialogState) {
          Future<void> runAuth(Future<UserCredential> Function() action) async {
            setDialogState(() {
              busy = true;
              errorMsg = null;
            });
            try {
              final cred = await action();
              final idToken = await cred.user?.getIdToken();
              if (idToken != null) _api.bearerToken = idToken;
              if (mounted) {
                setState(() => _firebaseUser = cred.user);
                Navigator.of(ctx).pop();
                ScaffoldMessenger.of(context).showSnackBar(
                  SnackBar(content: Text('Signed in as ${cred.user?.email ?? cred.user?.displayName ?? "user"}')),
                );
              }
              await _refreshData();
            } on FirebaseAuthException catch (e) {
              setDialogState(() {
                busy = false;
                errorMsg = e.message ?? e.code;
              });
            } catch (e) {
              setDialogState(() {
                busy = false;
                errorMsg = e.toString();
              });
            }
          }

          return AlertDialog(
            backgroundColor: TwiggyTheme.surface,
            title: const Row(
              children: [
                Icon(LucideIcons.shieldCheck, color: TwiggyTheme.gold, size: 20),
                SizedBox(width: 8),
                Text('Sign In to Twiggy Genie'),
              ],
            ),
            content: SizedBox(
              width: 380,
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  TextField(
                    controller: emailCtrl,
                    keyboardType: TextInputType.emailAddress,
                    decoration: const InputDecoration(labelText: 'Email', isDense: true),
                  ),
                  const SizedBox(height: 10),
                  TextField(
                    controller: passCtrl,
                    obscureText: true,
                    decoration: const InputDecoration(labelText: 'Password (min 6 chars)', isDense: true),
                  ),
                  if (errorMsg != null) ...[
                    const SizedBox(height: 10),
                    Text(errorMsg!, style: const TextStyle(color: TwiggyTheme.primary, fontSize: 12)),
                  ],
                  const SizedBox(height: 14),
                  Row(
                    children: [
                      Expanded(
                        child: ElevatedButton(
                          onPressed: busy
                              ? null
                              : () => runAuth(() => FirebaseAuth.instance.signInWithEmailAndPassword(
                                    email: emailCtrl.text.trim(),
                                    password: passCtrl.text,
                                  )),
                          child: const Text('Sign In'),
                        ),
                      ),
                      const SizedBox(width: 8),
                      Expanded(
                        child: OutlinedButton(
                          onPressed: busy
                              ? null
                              : () => runAuth(() => FirebaseAuth.instance.createUserWithEmailAndPassword(
                                    email: emailCtrl.text.trim(),
                                    password: passCtrl.text,
                                  )),
                          child: const Text('Create Account'),
                        ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 12),
                  const Divider(),
                  const SizedBox(height: 8),
                  OutlinedButton.icon(
                    onPressed: busy
                        ? null
                        : () => runAuth(() => FirebaseAuth.instance.signInWithPopup(GoogleAuthProvider())),
                    icon: const Icon(LucideIcons.globe, size: 16, color: TwiggyTheme.gold),
                    label: const Text('Continue with Google'),
                  ),
                ],
              ),
            ),
            actions: [
              TextButton(onPressed: () => Navigator.of(ctx).pop(), child: const Text('Close')),
            ],
          );
        },
      ),
    );
  }

  Future<void> _signOut() async {
    await FirebaseAuth.instance.signOut();
    _api.bearerToken = null;
    if (mounted) {
      setState(() => _firebaseUser = null);
      ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('Signed out. Switched to guest session.')));
    }
    await _bootstrap();
  }

  Future<void> _openMcpModal() async {
    final token = await _api.mintPersonalMcpToken() ?? _api.bearerToken ?? '';
    final mcpUrl = '${_api.baseUrl}/mcp';
    final snippet = const JsonEncoder.withIndent('  ').convert({
      'mcpServers': {
        'twiggy-genie': {
          'url': mcpUrl,
          'headers': {'Authorization': 'Bearer $token'},
        }
      }
    });
    if (!mounted) return;
    showDialog<void>(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: TwiggyTheme.surface,
        title: const Row(
          children: [
            Icon(LucideIcons.keyRound, color: TwiggyTheme.gold, size: 20),
            SizedBox(width: 8),
            Text('Connect External AI via MCP'),
          ],
        ),
        content: SizedBox(
          width: 480,
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              const Text(
                'Use this Bearer token in Cursor, Claude Desktop, or MCP Inspector to order food via Twiggy\'s /mcp server. '
                'Items added by external AI tools sync directly into your live cart.',
                style: TextStyle(fontSize: 13, color: TwiggyTheme.muted),
              ),
              const SizedBox(height: 12),
              Container(
                width: double.infinity,
                padding: const EdgeInsets.all(10),
                decoration: BoxDecoration(color: TwiggyTheme.surfaceAlt, borderRadius: BorderRadius.circular(8)),
                child: SelectableText(snippet, style: TwiggyTheme.mono(size: 11, color: TwiggyTheme.gold)),
              ),
            ],
          ),
        ),
        actions: [
          TextButton(
            onPressed: () {
              Clipboard.setData(ClipboardData(text: token));
              ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('Bearer token copied')));
            },
            child: const Text('Copy Token'),
          ),
          ElevatedButton(
            onPressed: () {
              Clipboard.setData(ClipboardData(text: snippet));
              Navigator.of(ctx).pop();
              ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('MCP JSON config copied')));
            },
            child: const Text('Copy MCP Config'),
          ),
        ],
      ),
    );
  }

  Future<void> _openGroupOrderModal() async {
    final restId = (_cart['restaurant_id'] ?? 'R001').toString();
    try {
      final res = await _api.createGroupOrder(restId);
      final sharePath = res['share_path']?.toString() ?? '/#/group/demo';
      final fullUrl = '${Uri.base.origin}$sharePath';
      final routeName = sharePath.startsWith('/#') ? sharePath.substring(2) : sharePath;
      if (!mounted) return;
      showDialog<void>(
        context: context,
        builder: (ctx) => AlertDialog(
          backgroundColor: TwiggyTheme.surface,
          title: const Row(
            children: [
              Icon(LucideIcons.users, color: TwiggyTheme.gold, size: 20),
              SizedBox(width: 8),
              Text('Shared Group Order Created'),
            ],
          ),
          content: SizedBox(
            width: 460,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  'Share this link with friends to order together from restaurant $restId. '
                  'Each friend sets their own diet & allergens and adds dishes live via Firestore.',
                  style: const TextStyle(fontSize: 13, color: TwiggyTheme.muted),
                ),
                const SizedBox(height: 12),
                Container(
                  width: double.infinity,
                  padding: const EdgeInsets.all(10),
                  decoration: BoxDecoration(color: TwiggyTheme.surfaceAlt, borderRadius: BorderRadius.circular(8)),
                  child: SelectableText(fullUrl, style: TwiggyTheme.mono(size: 12, color: TwiggyTheme.gold)),
                ),
              ],
            ),
          ),
          actions: [
            TextButton(
              onPressed: () {
                Clipboard.setData(ClipboardData(text: fullUrl));
                ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('Group share link copied')));
              },
              child: const Text('Copy Link'),
            ),
            ElevatedButton(
              onPressed: () {
                Navigator.of(ctx).pop();
                Navigator.of(context).pushNamed(routeName);
              },
              child: const Text('Open Group Room'),
            ),
          ],
        ),
      );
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
          if (_firebaseUser == null)
            TextButton.icon(
              onPressed: _openAuthDialog,
              icon: const Icon(LucideIcons.logIn, size: 16, color: TwiggyTheme.textPrimary),
              label: const Text('Sign In', style: TextStyle(color: TwiggyTheme.textPrimary)),
            )
          else
            Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                const Icon(LucideIcons.userCheck, size: 15, color: TwiggyTheme.gold),
                const SizedBox(width: 6),
                Text(
                  _firebaseUser!.displayName ?? _firebaseUser!.email ?? 'Signed In',
                  style: TwiggyTheme.mono(size: 12, color: TwiggyTheme.gold),
                ),
                IconButton(
                  tooltip: 'Sign Out',
                  onPressed: _signOut,
                  icon: const Icon(LucideIcons.logOut, size: 16, color: TwiggyTheme.muted),
                ),
              ],
            ),
          Tooltip(
            message: 'Start a shared group order link for friends',
            child: TextButton.icon(
              onPressed: _openGroupOrderModal,
              icon: const Icon(LucideIcons.users, size: 16, color: TwiggyTheme.muted),
              label: const Text('Group Order', style: TextStyle(color: TwiggyTheme.muted)),
            ),
          ),
          Tooltip(
            message: 'Get personal MCP Bearer token for Cursor / Claude Desktop / MCP Inspector',
            child: TextButton.icon(
              onPressed: _openMcpModal,
              icon: const Icon(LucideIcons.keyRound, size: 16, color: TwiggyTheme.gold),
              label: const Text('MCP Token', style: TextStyle(color: TwiggyTheme.gold)),
            ),
          ),
          const SizedBox(width: 12),
        ],
      ),
      body: Center(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 1280),
          child: Padding(
            padding: const EdgeInsets.all(16),
            child: Column(
              children: [
                if (_connecting || _connectionError != null)
                  Container(
                    width: double.infinity,
                    margin: const EdgeInsets.only(bottom: 10),
                    padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                    decoration: BoxDecoration(
                      color: TwiggyTheme.surface,
                      borderRadius: BorderRadius.circular(8),
                      border: Border.all(
                        color: (_connectionError != null ? TwiggyTheme.primary : TwiggyTheme.gold).withValues(alpha: 0.5),
                      ),
                    ),
                    child: Row(
                      children: [
                        Icon(
                          _connectionError != null ? LucideIcons.alertTriangle : LucideIcons.radio,
                          size: 15,
                          color: _connectionError != null ? TwiggyTheme.primary : TwiggyTheme.gold,
                        ),
                        const SizedBox(width: 8),
                        Expanded(
                          child: Text(
                            _connectionError ?? 'Syncing profile & live context with Twiggy API...',
                            style: TwiggyTheme.mono(size: 11, color: TwiggyTheme.muted),
                          ),
                        ),
                        if (_connectionError != null)
                          TextButton(onPressed: _bootstrap, child: const Text('Retry')),
                      ],
                    ),
                  ),
                Expanded(
                  child: isWide
                      ? Row(
                          children: [
                            Expanded(flex: 65, child: _buildChatTheater()),
                            const SizedBox(width: 16),
                            Expanded(flex: 35, child: _buildSidebar()),
                          ],
                        )
                      : _buildChatTheater(),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  Widget _buildChatTheater() {
    final chips = (_context['quickPrompts'] as List<dynamic>?)?.cast<String>() ??
        ['Order spicy veg under 300 in 30 mins', 'Light Jain lunch', 'Bhai kuch veg dinner mangwa de'];
    return Column(
      children: [
        Padding(
          padding: const EdgeInsets.only(bottom: 10),
          child: Align(
            alignment: Alignment.centerLeft,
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
