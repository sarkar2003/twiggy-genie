import 'dart:async';
import 'dart:convert';
import 'package:firebase_auth/firebase_auth.dart';
import 'package:firebase_core/firebase_core.dart';
import 'package:flutter/material.dart';
import 'package:lucide_icons_flutter/lucide_icons.dart';
import 'package:shimmer/shimmer.dart';
import 'chat/voice_controller.dart';
import 'core/api_client.dart';
import 'core/theme.dart';
import 'firebase_options.dart';
import 'group/group_order_screen.dart';
import 'settings/settings_screen.dart';

final TwiggyApiClient globalApi = TwiggyApiClient();

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  await Firebase.initializeApp(options: DefaultFirebaseOptions.web);
  runApp(const TwiggyGenieApp());
}

class TwiggyGenieApp extends StatelessWidget {
  const TwiggyGenieApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Twiggy Genie',
      debugShowCheckedModeBanner: false,
      theme: TwiggyTheme.dark(),
      onGenerateRoute: (settings) {
        final name = settings.name ?? '/';
        if (name.startsWith('/group/')) {
          final groupId = name.substring('/group/'.length);
          return MaterialPageRoute(builder: (_) => GroupOrderScreen(groupId: groupId, api: globalApi));
        }
        return MaterialPageRoute(builder: (_) => TwiggyWorkspaceScreen(api: globalApi));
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
  final TwiggyApiClient api;
  const TwiggyWorkspaceScreen({super.key, required this.api});

  @override
  State<TwiggyWorkspaceScreen> createState() => _TwiggyWorkspaceScreenState();
}

class _TwiggyWorkspaceScreenState extends State<TwiggyWorkspaceScreen> {
  TwiggyApiClient get _api => widget.api;
  final VoiceController _voice = VoiceController();
  final TextEditingController _inputCtrl = TextEditingController();
  final TextEditingController _budgetCtrl = TextEditingController(text: '500');
  final TextEditingController _addressCtrl = TextEditingController(text: 'MG Road, Bengaluru');
  final ScrollController _scrollCtrl = ScrollController();

  StreamSubscription<User?>? _authSub;
  StreamSubscription<Map<String, dynamic>>? _orderSseSub;
  final Map<String, String> _lastOrderStatus = {};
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

  // Editable profile form state
  String _city = 'Bengaluru';
  String _address = 'MG Road, Bengaluru';
  String _diet = 'veg';
  final Set<String> _allergens = {'peanut'};
  int? _budget = 500;

  // Last-applied profile snapshot (used to detect unsaved edits)
  String _appliedCity = 'Bengaluru';
  String _appliedAddress = 'MG Road, Bengaluru';
  String _appliedDiet = 'veg';
  Set<String> _appliedAllergens = {'peanut'};
  int? _appliedBudget = 500;

  String? _sessionId;
  bool _connecting = true;
  bool _applyingProfile = false;
  String? _connectionError;
  bool _streaming = false;

  static const _cities = ['Bengaluru', 'Mumbai', 'Delhi', 'Hyderabad', 'Pune', 'Chennai'];
  static const _defaultCityAddress = {
    'Bengaluru': 'MG Road, Bengaluru',
    'Mumbai': 'Bandra West, Mumbai',
    'Delhi': 'Connaught Place, Delhi',
    'Hyderabad': 'Banjara Hills, Hyderabad',
    'Pune': 'FC Road, Pune',
    'Chennai': 'T. Nagar, Chennai',
  };
  static const _diets = ['veg', 'jain', 'eggetarian', 'nonveg'];
  static const _allAllergens = ['peanut', 'tree_nut', 'dairy', 'egg', 'soy', 'gluten', 'shellfish'];

  bool get _hasUnappliedProfileChanges {
    if (_city != _appliedCity || _address.trim() != _appliedAddress.trim() || _diet != _appliedDiet || _budget != _appliedBudget) return true;
    if (_allergens.length != _appliedAllergens.length) return true;
    return !_allergens.containsAll(_appliedAllergens);
  }

  /// True whenever profile edits are unsaved OR currently syncing to the backend.
  bool get _isProfileLocked => _hasUnappliedProfileChanges || _applyingProfile;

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
          await _loadProfileFromServer();
          await _refreshData();
        }
      }
    });
    _bootstrap();
  }

  Future<void> _loadProfileFromServer() async {
    final p = await _api.getProfile().catchError((_) => null);
    if (p == null || !mounted) return;
    final city = p['city']?.toString();
    final address = p['address']?.toString();
    final diet = p['diet']?.toString().toLowerCase();
    final rawAllergens = (p['allergens'] as List<dynamic>?)?.map((e) => e.toString()).toSet() ?? <String>{};
    final rawBudget = p['budget'];
    final int? parsedBudget = rawBudget is num && rawBudget > 0 ? rawBudget.toInt() : null;
    setState(() {
      if (city != null && _cities.contains(city)) {
        _city = city;
        _appliedCity = city;
      }
      if (address != null && address.isNotEmpty) {
        _address = address;
        _appliedAddress = address;
        _addressCtrl.text = address;
      }
      if (diet != null && _diets.contains(diet)) {
        _diet = diet;
        _appliedDiet = diet;
      }
      _allergens
        ..clear()
        ..addAll(rawAllergens);
      _appliedAllergens = Set<String>.from(rawAllergens);
      _budget = parsedBudget;
      _appliedBudget = parsedBudget;
      _budgetCtrl.text = parsedBudget == null ? '' : parsedBudget.toString();
    });
  }

  @override
  void dispose() {
    _authSub?.cancel();
    _orderSseSub?.cancel();
    _inputCtrl.dispose();
    _budgetCtrl.dispose();
    _addressCtrl.dispose();
    _scrollCtrl.dispose();
    super.dispose();
  }

  /// Subscribes to GET /api/orders/events SSE so Active Orders and the Chat Timeline update live (G3).
  void _restartOrderSse() {
    _orderSseSub?.cancel();
    if (_api.bearerToken == null || !mounted) return;
    _orderSseSub = _api.streamOrderEvents().listen(
      (evt) {
        if (!mounted) return;
        final oid = evt['order_id']?.toString();
        final status = evt['status']?.toString();
        if (oid == null || status == null) return;

        final prev = _lastOrderStatus[oid];
        _lastOrderStatus[oid] = status;

        setState(() {
          final idx = _orders.indexWhere((o) => o['order_id'] == oid);
          if (idx >= 0) {
            _orders[idx] = evt;
          } else {
            _orders = [evt, ..._orders];
          }
          // Push a live status bubble into chat when an order transitions status (G3)
          if (prev != null && prev != status) {
            _messages.add(_ChatEntry(
              isUser: false,
              text: 'Live Order Update (${evt['restaurant_name']} • $oid): Status changed to $status • ETA ${evt['remaining_eta_minutes']} min.',
            ));
          }
        });
        if (prev != null && prev != status) _scrollToBottom();
      },
      onDone: () {
        if (mounted && _api.bearerToken != null) {
          Future.delayed(const Duration(seconds: 3), _restartOrderSse);
        }
      },
      onError: (_) {
        if (mounted && _api.bearerToken != null) {
          Future.delayed(const Duration(seconds: 5), _restartOrderSse);
        }
      },
    );
  }

  void _promptApplyRequired() {
    ScaffoldMessenger.of(context).hideCurrentSnackBar();
    if (_applyingProfile) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(
          backgroundColor: TwiggyTheme.surface,
          behavior: SnackBarBehavior.floating,
          content: Row(
            children: [
              Icon(LucideIcons.sparkles, color: TwiggyTheme.gold, size: 18),
              SizedBox(width: 10),
              Expanded(
                child: Text(
                  'Applying your profile & guardrails — please wait a moment...',
                  style: TextStyle(color: TwiggyTheme.textPrimary),
                ),
              ),
            ],
          ),
        ),
      );
      return;
    }
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        backgroundColor: TwiggyTheme.surface,
        behavior: SnackBarBehavior.floating,
        content: const Row(
          children: [
            Icon(LucideIcons.alertCircle, color: TwiggyTheme.primary, size: 18),
            SizedBox(width: 10),
            Expanded(
              child: Text(
                'Press "Apply" in Profile & Guardrails to save your changes before continuing.',
                style: TextStyle(color: TwiggyTheme.textPrimary),
              ),
            ),
          ],
        ),
        action: SnackBarAction(
          label: 'APPLY NOW',
          textColor: TwiggyTheme.gold,
          onPressed: _applyProfile,
        ),
      ),
    );
  }

  Future<void> _applyProfile() async {
    if (_applyingProfile) return;
    setState(() => _applyingProfile = true);
    final nextCity = _city;
    final nextAddress = _address.trim().isEmpty ? (_defaultCityAddress[nextCity] ?? nextCity) : _address.trim();
    final nextDiet = _diet;
    final nextAllergens = Set<String>.from(_allergens);
    final nextBudget = _budget;
    try {
      _sessionId = null; // fresh genie session with updated guardrails
      if (_firebaseUser != null) {
        final idTok = await _firebaseUser!.getIdToken();
        if (idTok != null) _api.bearerToken = idTok;
        await _api.updateProfile(
          diet: nextDiet,
          allergens: nextAllergens.toList(),
          city: nextCity,
          budget: nextBudget,
          address: nextAddress,
        );
        await _refreshData();
      } else {
        await _api.mintSessionToken(
          diet: nextDiet,
          allergens: nextAllergens.toList(),
          city: nextCity,
          budget: nextBudget,
          address: nextAddress,
        );
        await _refreshData();
      }
      // Commit applied state ONLY after the server call has completely finished
      _appliedCity = nextCity;
      _appliedAddress = nextAddress;
      _address = nextAddress;
      _addressCtrl.text = nextAddress;
      _appliedDiet = nextDiet;
      _appliedAllergens = nextAllergens;
      _appliedBudget = nextBudget;
      if (mounted) {
        ScaffoldMessenger.of(context).hideCurrentSnackBar();
        final budgetText = _appliedBudget == null ? 'No limit' : 'Rs.$_appliedBudget';
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(
            content: Text(
              'Profile applied: $_appliedCity • ${_appliedDiet.toUpperCase()} • Budget: $budgetText • Blocked: ${_appliedAllergens.isEmpty ? "none" : _appliedAllergens.join(", ")}',
            ),
          ),
        );
      }
    } catch (e) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text('Failed to apply profile: $e')),
        );
      }
    } finally {
      if (mounted) setState(() => _applyingProfile = false);
    }
  }

  Future<void> _bootstrap({bool forceNewEvalToken = false}) async {
    setState(() {
      _connecting = true;
      _connectionError = null;
    });
    try {
      if (_firebaseUser != null) {
        final idTok = await _firebaseUser!.getIdToken();
        if (idTok != null) _api.bearerToken = idTok;
      }
      if (forceNewEvalToken || _api.bearerToken == null) {
        await _api.mintSessionToken(
          diet: _appliedDiet,
          allergens: _appliedAllergens.toList(),
          city: _appliedCity,
          budget: _appliedBudget,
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
      for (final o in _orders) {
        final oid = o['order_id']?.toString();
        final st = o['status']?.toString();
        if (oid != null && st != null) _lastOrderStatus[oid] = st;
      }
    });
    _restartOrderSse();
  }

  Future<void> _sendMessage(String text) async {
    if (_isProfileLocked) {
      _promptApplyRequired();
      return;
    }
    final trimmed = text.trim();
    if (trimmed.isEmpty || _streaming) return;
    _inputCtrl.clear();

    if (_firebaseUser != null) {
      final freshTok = await _firebaseUser!.getIdToken();
      if (freshTok != null) _api.bearerToken = freshTok;
    } else if (_api.bearerToken == null) {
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
    await _bootstrap(forceNewEvalToken: true);
  }

  Future<void> _openSettings() async {
    if (_isProfileLocked) {
      _promptApplyRequired();
      return;
    }
    await Navigator.of(context).push(
      MaterialPageRoute(
        builder: (_) => SettingsScreen(
          api: _api,
          activeRestaurantId: _cart['restaurant_id']?.toString(),
        ),
      ),
    );
    // Refresh cart/orders when returning from Settings / Group Room without resetting token
    await _refreshData();
  }

  /// Wraps any region outside the Profile & Guardrails card so taps while dirty or applying are locked.
  Widget _guardOutsideProfile(Widget child) {
    if (!_isProfileLocked) return child;
    return GestureDetector(
      behavior: HitTestBehavior.opaque,
      onTap: _promptApplyRequired,
      child: AbsorbPointer(child: Opacity(opacity: 0.55, child: child)),
    );
  }

  Widget _shimmerBox({required double height, double? width, double radius = 8}) {
    return Shimmer.fromColors(
      baseColor: TwiggyTheme.surface,
      highlightColor: const Color(0xFF333333),
      child: Container(
        height: height,
        width: width ?? double.infinity,
        decoration: BoxDecoration(color: TwiggyTheme.surface, borderRadius: BorderRadius.circular(radius)),
      ),
    );
  }

  Widget _buildSidebarShimmer() {
    return ListView(
      children: [
        _shimmerBox(height: 290),
        const SizedBox(height: 12),
        _shimmerBox(height: 130),
        const SizedBox(height: 12),
        _shimmerBox(height: 90),
      ],
    );
  }

  @override
  Widget build(BuildContext context) {
    final isWide = MediaQuery.of(context).size.width >= 768;
    return Scaffold(
      endDrawer: isWide
          ? null
          : Drawer(
              backgroundColor: TwiggyTheme.bg,
              width: 340,
              child: SafeArea(
                child: Padding(
                  padding: const EdgeInsets.all(12),
                  child: _connecting ? _buildSidebarShimmer() : _buildSidebar(),
                ),
              ),
            ),
      appBar: AppBar(
        backgroundColor: TwiggyTheme.bg,
        surfaceTintColor: Colors.transparent,
        title: Row(
          children: [
            const Icon(LucideIcons.flame, color: TwiggyTheme.primary, size: 22),
            const SizedBox(width: 8),
            const Text('TWIGGY GENIE', style: TextStyle(fontWeight: FontWeight.w700, letterSpacing: 1.2)),
            const SizedBox(width: 12),
            if (_connecting && _context['weatherCondition'] == null)
              _shimmerBox(height: 24, width: 170, radius: 8)
            else if (_context['weatherCondition'] != null)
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
                      '$_appliedCity • ${_context['tempC']}°C • ${_context['mealSlot']}',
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
              onPressed: _isProfileLocked ? _promptApplyRequired : _openAuthDialog,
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
                  onPressed: _isProfileLocked ? _promptApplyRequired : _signOut,
                  icon: const Icon(LucideIcons.logOut, size: 16, color: TwiggyTheme.muted),
                ),
              ],
            ),
          Tooltip(
            message: 'Group Order Links & Remote MCP Token',
            child: TextButton.icon(
              onPressed: _openSettings,
              icon: const Icon(LucideIcons.layoutGrid, size: 16, color: TwiggyTheme.gold),
              label: const Text('Additional Features', style: TextStyle(color: TwiggyTheme.gold)),
            ),
          ),
          if (!isWide)
            Builder(
              builder: (ctx) => IconButton(
                tooltip: 'Profile, Cart & Orders',
                onPressed: () => Scaffold.of(ctx).openEndDrawer(),
                icon: const Icon(LucideIcons.slidersHorizontal, size: 18, color: TwiggyTheme.gold),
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
                            Expanded(flex: 65, child: _guardOutsideProfile(_buildChatTheater())),
                            const SizedBox(width: 16),
                            Expanded(flex: 35, child: _connecting ? _buildSidebarShimmer() : _buildSidebar()),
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
            child: _connecting
                ? Wrap(
                    spacing: 8,
                    runSpacing: 8,
                    children: [
                      _shimmerBox(height: 32, width: 190, radius: 16),
                      _shimmerBox(height: 32, width: 145, radius: 16),
                      _shimmerBox(height: 32, width: 210, radius: 16),
                    ],
                  )
                : Wrap(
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
          child: _connecting
              ? ListView(
                  children: [
                    _shimmerBox(height: 86, width: 520),
                    const SizedBox(height: 12),
                    Align(alignment: Alignment.centerRight, child: _shimmerBox(height: 54, width: 320)),
                    const SizedBox(height: 12),
                    _shimmerBox(height: 104, width: 560),
                  ],
                )
              : ListView.builder(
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
          onPressed: () async {
            final started = await _voice.toggleListen(onFinal: _sendMessage);
            if (!started && mounted) {
              ScaffoldMessenger.of(context).showSnackBar(
                const SnackBar(content: Text('Voice input unavailable in this browser or microphone permission denied.')),
              );
            }
          },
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
            enabled: !_isProfileLocked && !_connecting,
            onSubmitted: _sendMessage,
            decoration: InputDecoration(
              hintText: _connecting
                  ? 'Syncing profile & live context...'
                  : (_applyingProfile
                      ? 'Applying profile changes...'
                      : (_hasUnappliedProfileChanges
                          ? 'Press Apply in Profile & Guardrails first...'
                          : (_voice.listening
                              ? (_voice.liveTranscript.isEmpty ? 'Listening (${_voice.localeId})...' : _voice.liveTranscript)
                              : 'Order in English or Hinglish...'))),
            ),
          ),
        ),
        const SizedBox(width: 8),
        ElevatedButton.icon(
          onPressed: (_streaming || _isProfileLocked || _connecting) ? null : () => _sendMessage(_inputCtrl.text),
          icon: const Icon(LucideIcons.send, size: 16),
          label: const Text('Send'),
        ),
      ],
    );
  }

  Widget _buildSidebar() {
    final items = (_cart['items'] as List<dynamic>?) ?? [];
    final dirty = _hasUnappliedProfileChanges;

    return ListView(
      children: [
        // Profile & Guardrails Card (remains interactive while dirty, highlighted with Apply prompt)
        Container(
          decoration: BoxDecoration(
            color: TwiggyTheme.surface,
            borderRadius: BorderRadius.circular(8),
            border: Border.all(
              color: dirty ? TwiggyTheme.primary : TwiggyTheme.muted.withValues(alpha: 0.16),
              width: dirty ? 1.8 : 1,
            ),
          ),
          padding: const EdgeInsets.all(14),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Icon(LucideIcons.slidersHorizontal, size: 16, color: dirty ? TwiggyTheme.primary : TwiggyTheme.gold),
                  const SizedBox(width: 8),
                  const Text('Profile & Guardrails', style: TextStyle(fontWeight: FontWeight.w700)),
                  const Spacer(),
                  if (_applyingProfile)
                    Shimmer.fromColors(
                      baseColor: TwiggyTheme.primary,
                      highlightColor: TwiggyTheme.gold,
                      child: Container(
                        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
                        decoration: BoxDecoration(
                          color: TwiggyTheme.primary,
                          borderRadius: BorderRadius.circular(8),
                        ),
                        child: const Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            Icon(LucideIcons.sparkles, size: 13, color: TwiggyTheme.textPrimary),
                            SizedBox(width: 6),
                            Text('Applying...', style: TextStyle(fontSize: 12, fontWeight: FontWeight.w600)),
                          ],
                        ),
                      ),
                    )
                  else
                    ElevatedButton(
                      style: ElevatedButton.styleFrom(
                        backgroundColor: dirty ? TwiggyTheme.primary : TwiggyTheme.surfaceAlt,
                        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
                      ),
                      onPressed: dirty ? _applyProfile : null,
                      child: Text(dirty ? 'Apply Changes' : 'Applied', style: const TextStyle(fontSize: 12)),
                    ),
                ],
              ),
              if (dirty) ...[
                const SizedBox(height: 8),
                Container(
                  width: double.infinity,
                  padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                  decoration: BoxDecoration(
                    color: TwiggyTheme.primary.withValues(alpha: 0.16),
                    borderRadius: BorderRadius.circular(6),
                  ),
                  child: const Text(
                    'Unsaved changes — press "Apply Changes" to update guardrails and unlock chat.',
                    style: TextStyle(fontSize: 11, color: TwiggyTheme.textPrimary),
                  ),
                ),
              ],
              const SizedBox(height: 10),
              AbsorbPointer(
                absorbing: _applyingProfile,
                child: Opacity(
                  opacity: _applyingProfile ? 0.6 : 1.0,
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      DropdownButtonFormField<String>(
                        initialValue: _city,
                        decoration: const InputDecoration(labelText: 'Delivery City', isDense: true),
                        items: _cities.map((c) => DropdownMenuItem(value: c, child: Text(c))).toList(),
                        onChanged: (v) {
                          if (v == null || v == _city) return;
                          final nextDef = _defaultCityAddress[v] ?? v;
                          setState(() {
                            _city = v;
                            _address = nextDef;
                            _addressCtrl.text = nextDef;
                          });
                        },
                      ),
                      const SizedBox(height: 8),
                      TextField(
                        controller: _addressCtrl,
                        enabled: !_applyingProfile,
                        decoration: const InputDecoration(
                          labelText: 'Delivery Address',
                          hintText: 'Street, locality, city',
                          isDense: true,
                        ),
                        onChanged: (v) => setState(() => _address = v),
                      ),
                      const SizedBox(height: 8),
                      DropdownButtonFormField<String>(
                        initialValue: _diet,
                        decoration: const InputDecoration(labelText: 'Dietary Preference (Hard Guardrail)', isDense: true),
                        items: _diets.map((d) => DropdownMenuItem(value: d, child: Text(d.toUpperCase()))).toList(),
                        onChanged: (v) => setState(() => _diet = v ?? _diet),
                      ),
                      const SizedBox(height: 8),
                      TextField(
                        controller: _budgetCtrl,
                        enabled: !_applyingProfile,
                        keyboardType: TextInputType.number,
                        decoration: const InputDecoration(
                          labelText: 'Budget in Rs. (Optional, e.g. 500)',
                          hintText: 'Leave blank for no limit',
                          isDense: true,
                        ),
                        onChanged: (v) {
                          final trimmed = v.trim();
                          final parsed = trimmed.isEmpty ? null : int.tryParse(trimmed);
                          setState(() {
                            _budget = (parsed != null && parsed > 0) ? parsed : null;
                          });
                        },
                      ),
                      const SizedBox(height: 12),
                      const Row(
                        children: [
                          Icon(LucideIcons.ban, size: 14, color: TwiggyTheme.primary),
                          SizedBox(width: 6),
                          Text('Blocked Allergens (Strictly Excluded)', style: TextStyle(fontSize: 12, fontWeight: FontWeight.w600)),
                        ],
                      ),
                      const SizedBox(height: 3),
                      Text(
                        'Red X = blocked. Genie will refuse any dish containing selected allergens.',
                        style: TextStyle(fontSize: 11, color: TwiggyTheme.muted.withValues(alpha: 0.75)),
                      ),
                      const SizedBox(height: 8),
                      Wrap(
                        spacing: 6,
                        runSpacing: 6,
                        children: _allAllergens.map((a) {
                          final blocked = _allergens.contains(a);
                          return FilterChip(
                            showCheckmark: false,
                            avatar: Icon(
                              blocked ? LucideIcons.x : LucideIcons.plus,
                              size: 13,
                              color: blocked ? TwiggyTheme.primary : TwiggyTheme.muted,
                            ),
                            label: Text(
                              a.replaceAll('_', ' '),
                              style: TwiggyTheme.mono(
                                size: 11,
                                color: blocked ? TwiggyTheme.textPrimary : TwiggyTheme.muted,
                              ),
                            ),
                            selected: blocked,
                            backgroundColor: TwiggyTheme.surfaceAlt,
                            selectedColor: TwiggyTheme.primary.withValues(alpha: 0.25),
                            side: BorderSide(
                              color: blocked ? TwiggyTheme.primary : TwiggyTheme.muted.withValues(alpha: 0.25),
                            ),
                            onSelected: (sel) => setState(() => sel ? _allergens.add(a) : _allergens.remove(a)),
                          );
                        }).toList(),
                      ),
                    ],
                  ),
                ),
              ),
            ],
          ),
        ),
        const SizedBox(height: 12),
        // Cart & Orders are guarded when profile changes haven't been applied yet
        _guardOutsideProfile(
          Column(
            children: [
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
                      else ...[
                        ...items.map((it) => ListTile(
                              dense: true,
                              contentPadding: EdgeInsets.zero,
                              title: Text('${it['dishName']} x${it['quantity']}'),
                              trailing: Text('Rs.${it['unitPrice']}', style: TwiggyTheme.mono(size: 12)),
                            )),
                        const SizedBox(height: 8),
                        SizedBox(
                          width: double.infinity,
                          child: ElevatedButton.icon(
                            onPressed: (_streaming || _isProfileLocked)
                                ? null
                                : () => _sendMessage('Preview and place my current cart order'),
                            icon: const Icon(LucideIcons.checkCircle, size: 15),
                            label: const Text('Preview & Place Order'),
                          ),
                        ),
                      ],
                    ],
                  ),
                ),
              ),
              if (_orders.isNotEmpty) ..._buildOrderSections(),
            ],
          ),
        ),
      ],
    );
  }

  List<Widget> _buildOrderSections() {
    final activeOrders = _orders.where((o) {
      final st = (o['status'] ?? '').toString();
      return st != 'DELIVERED' && st != 'CANCELLED';
    }).toList();
    final pastOrders = _orders.where((o) {
      final st = (o['status'] ?? '').toString();
      return st == 'DELIVERED' || st == 'CANCELLED';
    }).toList();

    return [
      if (activeOrders.isNotEmpty) ...[
        const SizedBox(height: 12),
        Card(
          child: Padding(
            padding: const EdgeInsets.all(14),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Row(
                  children: [
                    Icon(LucideIcons.radio, size: 15, color: TwiggyTheme.primary),
                    SizedBox(width: 6),
                    Text('Active Orders (Live SSE)', style: TextStyle(fontWeight: FontWeight.w700)),
                  ],
                ),
                const SizedBox(height: 8),
                ...activeOrders.take(3).map((o) {
                  final status = (o['status'] ?? 'PLACED').toString();
                  final itemsText = _formatOrderItems(o['items']);
                  final stepIdx = switch (status) {
                    'PLACED' => 1,
                    'ACCEPTED' => 2,
                    'PREPARING' => 3,
                    'OUT_FOR_DELIVERY' => 4,
                    _ => 0,
                  };
                  return Padding(
                    padding: const EdgeInsets.only(bottom: 10),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Row(
                          children: [
                            Expanded(
                              child: Text(
                                '${o['restaurant_name']} (${o['order_id']})',
                                style: const TextStyle(fontWeight: FontWeight.w600, fontSize: 13),
                              ),
                            ),
                            Text('Rs.${o['total_rupees']}', style: TwiggyTheme.mono(size: 12, color: TwiggyTheme.gold)),
                          ],
                        ),
                        const SizedBox(height: 4),
                        if (itemsText.isNotEmpty) ...[
                          Text(itemsText, style: TwiggyTheme.mono(size: 11, color: TwiggyTheme.textPrimary)),
                          const SizedBox(height: 3),
                        ],
                        Text(
                          '$status • ETA ${o['remaining_eta_minutes']} min',
                          style: TwiggyTheme.mono(size: 11, color: TwiggyTheme.gold),
                        ),
                        if (stepIdx > 0) ...[
                          const SizedBox(height: 6),
                          LinearProgressIndicator(
                            value: stepIdx / 5.0,
                            backgroundColor: TwiggyTheme.surfaceAlt,
                            color: TwiggyTheme.primary,
                            minHeight: 5,
                            borderRadius: BorderRadius.circular(4),
                          ),
                        ],
                      ],
                    ),
                  );
                }),
              ],
            ),
          ),
        ),
      ],
      if (pastOrders.isNotEmpty) ...[
        const SizedBox(height: 12),
        Card(
          child: ExpansionTile(
            tilePadding: const EdgeInsets.symmetric(horizontal: 14, vertical: 2),
            childrenPadding: const EdgeInsets.fromLTRB(14, 0, 14, 12),
            leading: const Icon(LucideIcons.history, size: 16, color: TwiggyTheme.muted),
            title: Text(
              'Order History (${pastOrders.length})',
              style: const TextStyle(fontWeight: FontWeight.w700, fontSize: 14),
            ),
            children: pastOrders.take(5).map((o) {
              final status = (o['status'] ?? '').toString();
              final delivered = status == 'DELIVERED';
              final itemsText = _formatOrderItems(o['items']);
              return ListTile(
                dense: true,
                contentPadding: EdgeInsets.zero,
                leading: Icon(
                  delivered ? LucideIcons.checkCircle : LucideIcons.ban,
                  size: 15,
                  color: delivered ? TwiggyTheme.gold : TwiggyTheme.primary,
                ),
                title: Text('${o['restaurant_name']} (${o['order_id']})', style: const TextStyle(fontSize: 13)),
                subtitle: Text(
                  itemsText.isEmpty ? status : '$itemsText\n$status',
                  style: TwiggyTheme.mono(size: 11, color: TwiggyTheme.muted),
                ),
                isThreeLine: itemsText.isNotEmpty,
                trailing: Text('Rs.${o['total_rupees']}', style: TwiggyTheme.mono(size: 12, color: TwiggyTheme.gold)),
              );
            }).toList(),
          ),
        ),
      ],
    ];
  }

  String _formatOrderItems(dynamic rawItems) {
    if (rawItems is! List || rawItems.isEmpty) return '';
    return rawItems
        .map((it) {
          if (it is Map) {
            final name = it['dishName'] ?? it['dish_name'] ?? it['dishId'] ?? 'Dish';
            final qty = it['quantity'] ?? 1;
            return '$name x$qty';
          }
          return it.toString();
        })
        .join(', ');
  }
}
