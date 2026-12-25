import 'dart:async';
import 'dart:convert';
import 'package:cloud_firestore/cloud_firestore.dart';
import 'package:flutter/material.dart';
import 'package:http/http.dart' as http;
import 'package:lucide_icons_flutter/lucide_icons.dart';
import 'package:shimmer/shimmer.dart';
import '../core/api_client.dart';
import '../core/theme.dart';

/// Shared-link Group Order Room (/#/group/<groupId>):
/// - Shimmer skeletons while menu / Firestore basket load (design.md: shimmer, no circular spinners)
/// - Proper timeout (15s), error state, and Retry handling
/// - Left: Friend's personal Genie Chat + Interactive Clickable Menu
/// - Right: Friend Profile (Name, Diet, Red-X Blocked Allergens) + Live Group Basket (Firestore stream)
class GroupOrderScreen extends StatefulWidget {
  final String groupId;
  final TwiggyApiClient api;

  const GroupOrderScreen({super.key, required this.groupId, required this.api});

  @override
  State<GroupOrderScreen> createState() => _GroupOrderScreenState();
}

class _GroupOrderScreenState extends State<GroupOrderScreen> {
  final TextEditingController _nameCtrl = TextEditingController(text: 'Friend');
  final TextEditingController _chatCtrl = TextEditingController();
  final ScrollController _chatScroll = ScrollController();

  final TwiggyApiClient _friendApi = TwiggyApiClient();
  final String _participantId = 'p_${DateTime.now().millisecondsSinceEpoch % 100000}';
  final String _editToken = 'tok_${DateTime.now().microsecondsSinceEpoch}';
  String? _authenticatedUid;
  Timer? _syncTimer;
  StreamSubscription<DocumentSnapshot<Map<String, dynamic>>>? _fsSub;
  Map<String, dynamic>? _liveGroupData;
  bool _loadingBasket = true;

  String _diet = 'veg';
  final Set<String> _allergens = {};
  String _restaurantId = '';
  String _restaurantName = '';
  String _city = 'Bengaluru';
  List<Map<String, dynamic>> _menu = [];
  bool _loadingMenu = true;
  String? _menuError;
  String? _addingDishId;
  bool _checkingOutGroup = false;
  bool _streaming = false;
  String? _sessionId;
  String? _statusMsg;
  bool _statusIsError = false;

  final List<({bool isUser, String text})> _chat = [
    (
      isUser: false,
      text: 'Welcome to the Group Order Room! Set your name, diet, and blocked allergens on the right, then browse the menu or ask me to recommend safe dishes from this restaurant.',
    ),
  ];

  static const _diets = ['veg', 'jain', 'eggetarian', 'nonveg'];
  static const _allAllergens = ['peanut', 'tree_nut', 'dairy', 'egg', 'soy', 'gluten', 'shellfish'];

  @override
  void initState() {
    super.initState();
    _detectAuthenticatedUser();
    _loadGroupAndMenu();
    _startLiveBasketSync();
  }

  Future<void> _detectAuthenticatedUser() async {
    if (widget.api.bearerToken == null) return;
    try {
      final res = await http.get(
        Uri.parse('${widget.api.baseUrl}/api/profile'),
        headers: {'Authorization': 'Bearer ${widget.api.bearerToken}'},
      ).timeout(const Duration(seconds: 8));
      if (res.statusCode == 200 && mounted) {
        final data = jsonDecode(res.body) as Map<String, dynamic>;
        setState(() => _authenticatedUid = data['id']?.toString());
      }
    } catch (_) {}
  }

  bool get _isHost =>
      _authenticatedUid != null &&
      _liveGroupData != null &&
      _liveGroupData!['hostUid']?.toString() == _authenticatedUid;

  String get _myEffectiveParticipantId => _isHost ? _authenticatedUid! : _participantId;

  @override
  void dispose() {
    _syncTimer?.cancel();
    _fsSub?.cancel();
    _nameCtrl.dispose();
    _chatCtrl.dispose();
    _chatScroll.dispose();
    super.dispose();
  }

  /// Combines real-time Cloud Firestore snapshots with a 3s HTTP fallback poll
  /// so both host and friends always see every dish addition immediately.
  void _startLiveBasketSync() {
    _fsSub = FirebaseFirestore.instance
        .collection('groupOrders')
        .doc(widget.groupId)
        .snapshots()
        .listen((snap) {
      if (!mounted) return;
      if (snap.exists && snap.data() != null) {
        setState(() {
          _liveGroupData = snap.data();
          _loadingBasket = false;
        });
      }
    }, onError: (_) {});

    _fetchGroupSnapshotHttp();
    _syncTimer = Timer.periodic(const Duration(seconds: 3), (_) => _fetchGroupSnapshotHttp());
  }

  Future<void> _fetchGroupSnapshotHttp() async {
    try {
      final res = await http
          .get(Uri.parse('${widget.api.baseUrl}/api/groups/${widget.groupId}/public'))
          .timeout(const Duration(seconds: 8));
      if (res.statusCode == 200 && mounted) {
        final data = jsonDecode(res.body) as Map<String, dynamic>;
        setState(() {
          _liveGroupData = data;
          _loadingBasket = false;
        });
      }
    } catch (_) {}
  }

  Future<void> _loadGroupAndMenu() async {
    if (!mounted) return;
    setState(() {
      _loadingMenu = true;
      _menuError = null;
    });
    try {
      final res = await http
          .get(Uri.parse('${widget.api.baseUrl}/api/groups/${widget.groupId}/menu/public'))
          .timeout(const Duration(seconds: 15));
      if (res.statusCode == 200) {
        final data = jsonDecode(res.body) as Map<String, dynamic>;
        final rawDishes = (data['dishes'] as List<dynamic>?) ?? [];
        if (mounted) {
          setState(() {
            _restaurantId = (data['restaurant_id'] ?? '').toString();
            _restaurantName = (data['restaurant_name'] ?? _restaurantId).toString();
            _city = (data['city'] ?? 'Bengaluru').toString();
            _menu = rawDishes.map((e) => Map<String, dynamic>.from(e as Map)).toList();
            _loadingMenu = false;
            _menuError = null;
          });
        }
        await _syncFriendChatSession();
      } else {
        if (mounted) {
          setState(() {
            _loadingMenu = false;
            _menuError = 'Could not load group menu (HTTP ${res.statusCode}). Check the group link or tap Retry.';
          });
        }
      }
    } on TimeoutException {
      if (mounted) {
        setState(() {
          _loadingMenu = false;
          _menuError = 'Menu request timed out after 15s (server may be warming up). Tap Retry.';
        });
      }
    } catch (e) {
      if (mounted) {
        setState(() {
          _loadingMenu = false;
          _menuError = 'Network error loading menu: $e';
        });
      }
    }
  }

  Future<void> _syncFriendChatSession() async {
    try {
      _sessionId = null;
      await _friendApi.mintSessionToken(
        diet: _diet,
        allergens: _allergens.toList(),
        city: _city,
        budget: 500,
      );
    } catch (_) {}
  }

  bool _isDishSafeForFriend(Map<String, dynamic> dish) {
    final vt = (dish['veg_type'] ?? 'veg').toString();
    final jain = dish['jain_friendly'] == true;
    final dietOk = switch (_diet) {
      'jain' => vt == 'veg' && jain,
      'veg' => vt == 'veg',
      'eggetarian' => vt == 'veg' || vt == 'egg',
      _ => true,
    };
    if (!dietOk) return false;
    final dishAllergens = ((dish['allergens'] as List<dynamic>?) ?? []).map((e) => e.toString()).toSet();
    return dishAllergens.intersection(_allergens).isEmpty;
  }

  Future<void> _addDishToGroup(Map<String, dynamic> dish, {int delta = 1}) async {
    final dishId = dish['id'].toString();
    if (_addingDishId != null) return;
    setState(() {
      _addingDishId = dishId;
      _statusMsg = null;
      _statusIsError = false;
    });
    try {
      final uri = _isHost
          ? Uri.parse('${widget.api.baseUrl}/api/groups/${widget.groupId}/items')
          : Uri.parse('${widget.api.baseUrl}/api/groups/${widget.groupId}/public');
      final headers = <String, String>{
        'Content-Type': 'application/json',
        if (_isHost && widget.api.bearerToken != null) 'Authorization': 'Bearer ${widget.api.bearerToken}',
      };
      final res = await http
          .post(
            uri,
            headers: headers,
            body: jsonEncode({
              'participant_id': _myEffectiveParticipantId,
              'edit_token': _editToken,
              'participant_name': _isHost
                  ? '${_nameCtrl.text.trim().isEmpty ? "Host" : _nameCtrl.text.trim()} (Host)'
                  : (_nameCtrl.text.trim().isEmpty ? 'Friend' : _nameCtrl.text.trim()),
              'diet': _diet,
              'allergens': _allergens.toList(),
              'dish_id': dishId,
              'quantity': delta,
            }),
          )
          .timeout(const Duration(seconds: 15));
      if (!mounted) return;
      if (res.statusCode >= 400) {
        String msg = res.body;
        try {
          msg = (jsonDecode(res.body)['message'] ?? res.body).toString();
        } catch (_) {}
        setState(() {
          _statusMsg = 'Guardrail blocked: $msg';
          _statusIsError = true;
        });
      } else {
        final updatedGroup = jsonDecode(res.body) as Map<String, dynamic>;
        setState(() {
          _liveGroupData = updatedGroup;
          _loadingBasket = false;
          _statusMsg = delta > 0
              ? 'Added ${dish['name']} to your group basket.'
              : 'Updated ${dish['name']} quantity in your group basket.';
          _statusIsError = false;
        });
      }
    } on TimeoutException {
      if (mounted) {
        setState(() {
          _statusMsg = 'Request timed out after 15s. Please try again.';
          _statusIsError = true;
        });
      }
    } catch (e) {
      if (mounted) {
        setState(() {
          _statusMsg = 'Error updating item: $e';
          _statusIsError = true;
        });
      }
    } finally {
      if (mounted) setState(() => _addingDishId = null);
    }
  }

  Future<void> _checkoutGroupOrder() async {
    if (_checkingOutGroup) return;
    setState(() {
      _checkingOutGroup = true;
      _statusMsg = null;
      _statusIsError = false;
    });
    try {
      final preview = await widget.api.checkoutGroupOrder(widget.groupId);
      if (!mounted) return;
      final cid = preview['confirmation_id']?.toString() ?? '';
      final total = preview['total_rupees'] ?? 0;
      final eta = preview['eta_minutes'] ?? 0;
      final address = preview['delivery_address'] ?? '';
      final requiresDouble = preview['requires_double_confirm'] == true;
      final warnings = (preview['warnings'] as List<dynamic>?)?.map((e) => e.toString()).toList() ?? [];

      bool confirmedStep1 = false;
      bool placing = false;
      String? dialogErr;

      await showDialog<void>(
        context: context,
        builder: (ctx) => StatefulBuilder(
          builder: (ctx, setDialogState) => AlertDialog(
            backgroundColor: TwiggyTheme.surface,
            title: const Row(
              children: [
                Icon(LucideIcons.checkCircle, color: TwiggyTheme.gold, size: 20),
                SizedBox(width: 8),
                Text('Confirm Group Order'),
              ],
            ),
            content: SizedBox(
              width: 420,
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text('Restaurant: $_restaurantName', style: const TextStyle(fontWeight: FontWeight.w600)),
                  const SizedBox(height: 6),
                  Text('Total: Rs.$total • ETA: $eta min', style: TwiggyTheme.mono(size: 13, color: TwiggyTheme.gold)),
                  const SizedBox(height: 4),
                  Text('Delivery to: $address', style: const TextStyle(fontSize: 13, color: TwiggyTheme.muted)),
                  const SizedBox(height: 6),
                  Text('Confirmation ID: $cid', style: TwiggyTheme.mono(size: 11, color: TwiggyTheme.muted)),
                  for (final w in warnings) ...[
                    const SizedBox(height: 8),
                    Text(w, style: const TextStyle(fontSize: 12, color: TwiggyTheme.primary)),
                  ],
                  if (requiresDouble && confirmedStep1) ...[
                    const SizedBox(height: 10),
                    const Text(
                      'Second Confirmation Required (> Rs.2,000): Please confirm one more time to place this group order.',
                      style: TextStyle(fontSize: 12, fontWeight: FontWeight.w600, color: TwiggyTheme.gold),
                    ),
                  ],
                  if (dialogErr != null) ...[
                    const SizedBox(height: 8),
                    Text(dialogErr!, style: const TextStyle(fontSize: 12, color: TwiggyTheme.primary)),
                  ],
                ],
              ),
            ),
            actions: [
              TextButton(onPressed: placing ? null : () => Navigator.of(ctx).pop(), child: const Text('Cancel')),
              ElevatedButton(
                onPressed: placing
                    ? null
                    : () async {
                        if (requiresDouble && !confirmedStep1) {
                          setDialogState(() => confirmedStep1 = true);
                          return;
                        }
                        setDialogState(() {
                          placing = true;
                          dialogErr = null;
                        });
                        try {
                          final placed = await widget.api.placeGroupOrder(
                            widget.groupId,
                            cid,
                            highValueConfirmed: requiresDouble && confirmedStep1,
                          );
                          if (!mounted) return;
                          Navigator.of(ctx).pop();
                          setState(() {
                            _statusMsg = 'Group order placed (${placed['order_id']}) • Status: ${placed['status']} • ETA ${placed['remaining_eta_minutes']} min.';
                            _statusIsError = false;
                          });
                          await _fetchGroupSnapshotHttp();
                        } catch (e) {
                          setDialogState(() {
                            placing = false;
                            dialogErr = e.toString();
                          });
                        }
                      },
                child: Text(placing
                    ? 'Placing...'
                    : (requiresDouble && !confirmedStep1 ? 'Confirm (Step 1 of 2)' : 'Place Group Order')),
              ),
            ],
          ),
        ),
      );
    } catch (e) {
      if (mounted) {
        setState(() {
          _statusMsg = 'Checkout failed: $e';
          _statusIsError = true;
        });
      }
    } finally {
      if (mounted) setState(() => _checkingOutGroup = false);
    }
  }

  Future<void> _askGroupGenie(String text) async {
    final trimmed = text.trim();
    if (trimmed.isEmpty || _streaming) return;
    _chatCtrl.clear();

    if (_friendApi.bearerToken == null) {
      await _syncFriendChatSession();
    }

    setState(() {
      _chat.add((isUser: true, text: trimmed));
      _chat.add((isUser: false, text: ''));
      _streaming = true;
    });

    final restLabel = _restaurantName.isEmpty ? widget.groupId : '$_restaurantName ($_restaurantId)';
    final scopedPrompt =
        '[Group Order at $restLabel in $_city] '
        'Only recommend safe dishes from restaurant $_restaurantId for my diet ($_diet) and blocked allergens (${_allergens.isEmpty ? "none" : _allergens.join(", ")}). '
        'OWNERSHIP GUARDRAIL: Only the person who added an item can increase, reduce, or remove it — if the user asks to change or reduce another participant\'s or the Host\'s items, politely refuse and explain this guardrail. '
        'User asks: $trimmed';

    String reply = '';
    try {
      await for (final evt in _friendApi.streamChat(scopedPrompt, sessionId: _sessionId)) {
        if (!mounted) break;
        if (evt.event == 'text_delta') {
          reply += (evt.data['delta'] ?? '').toString();
          setState(() => _chat[_chat.length - 1] = (isUser: false, text: reply));
        } else if (evt.event == 'done') {
          _sessionId = evt.data['session_id']?.toString() ?? _sessionId;
        } else if (evt.event == 'error') {
          reply = 'Error: ${evt.data['message']}';
          setState(() => _chat[_chat.length - 1] = (isUser: false, text: reply));
        }
      }
      if (mounted && reply.isEmpty) {
        setState(() => _chat[_chat.length - 1] = (isUser: false, text: 'No response received. Please try again.'));
      }
    } on TimeoutException {
      if (mounted) {
        setState(() => _chat[_chat.length - 1] = (isUser: false, text: 'Genie response timed out. Please try again.'));
      }
    } catch (e) {
      if (mounted) {
        setState(() => _chat[_chat.length - 1] = (isUser: false, text: 'Error: $e'));
      }
    } finally {
      if (mounted) setState(() => _streaming = false);
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (_chatScroll.hasClients) {
          _chatScroll.jumpTo(_chatScroll.position.maxScrollExtent);
        }
      });
    }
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

  @override
  Widget build(BuildContext context) {
    final isWide = MediaQuery.of(context).size.width >= 820;
    return Scaffold(
      appBar: AppBar(
        backgroundColor: TwiggyTheme.bg,
        surfaceTintColor: Colors.transparent,
        title: Row(
          children: [
            const Icon(LucideIcons.users, color: TwiggyTheme.gold, size: 20),
            const SizedBox(width: 8),
            if (_loadingMenu && _restaurantName.isEmpty)
              _shimmerBox(height: 18, width: 220, radius: 4)
            else
              Flexible(
                child: Text(
                  'GROUP ROOM • ${_restaurantName.isEmpty ? "Unavailable" : _restaurantName} (${widget.groupId})',
                  style: TwiggyTheme.mono(size: 13, color: TwiggyTheme.gold),
                  overflow: TextOverflow.ellipsis,
                ),
              ),
          ],
        ),
        actions: [
          IconButton(
            tooltip: 'Refresh Group Menu',
            onPressed: _loadingMenu ? null : _loadGroupAndMenu,
            icon: const Icon(LucideIcons.refreshCw, size: 17, color: TwiggyTheme.muted),
          ),
          const SizedBox(width: 8),
        ],
      ),
      body: Center(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 1280),
          child: Padding(
            padding: const EdgeInsets.all(16),
            child: isWide
                ? Row(
                    children: [
                      Expanded(flex: 60, child: _buildLeftWorkspace()),
                      const SizedBox(width: 16),
                      Expanded(flex: 40, child: _buildRightPanel()),
                    ],
                  )
                : _buildLeftWorkspace(),
          ),
        ),
      ),
    );
  }

  Widget _buildLeftWorkspace() {
    return DefaultTabController(
      length: 2,
      initialIndex: 1, // Open on Browse & Add Menu so friends immediately see shimmer -> dishes
      child: Column(
        children: [
          Container(
            decoration: BoxDecoration(color: TwiggyTheme.surface, borderRadius: BorderRadius.circular(8)),
            child: const TabBar(
              indicatorColor: TwiggyTheme.primary,
              labelColor: TwiggyTheme.textPrimary,
              unselectedLabelColor: TwiggyTheme.muted,
              tabs: [
                Tab(icon: Icon(LucideIcons.messageSquare, size: 16), text: 'Ask Genie (For Your Diet)'),
                Tab(icon: Icon(LucideIcons.utensils, size: 16), text: 'Browse & Add Any Dish'),
              ],
            ),
          ),
          const SizedBox(height: 12),
          if (_statusMsg != null)
            Container(
              width: double.infinity,
              margin: const EdgeInsets.only(bottom: 10),
              padding: const EdgeInsets.all(10),
              decoration: BoxDecoration(
                color: TwiggyTheme.surface,
                borderRadius: BorderRadius.circular(8),
                border: Border.all(
                  color: (_statusIsError ? TwiggyTheme.primary : TwiggyTheme.gold).withValues(alpha: 0.6),
                ),
              ),
              child: Row(
                children: [
                  Icon(
                    _statusIsError ? LucideIcons.ban : LucideIcons.checkCircle,
                    size: 16,
                    color: _statusIsError ? TwiggyTheme.primary : TwiggyTheme.gold,
                  ),
                  const SizedBox(width: 8),
                  Expanded(
                    child: Text(
                      _statusMsg!,
                      style: TwiggyTheme.mono(
                        size: 12,
                        color: _statusIsError ? TwiggyTheme.textPrimary : TwiggyTheme.gold,
                      ),
                    ),
                  ),
                ],
              ),
            ),
          Expanded(
            child: TabBarView(
              children: [_buildGroupChatTab(), _buildMenuTab()],
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildGroupChatTab() {
    return Column(
      children: [
        Expanded(
          child: ListView.builder(
            controller: _chatScroll,
            itemCount: _chat.length,
            itemBuilder: (_, i) {
              final m = _chat[i];
              return Align(
                alignment: m.isUser ? Alignment.centerRight : Alignment.centerLeft,
                child: Container(
                  margin: const EdgeInsets.only(bottom: 10),
                  padding: const EdgeInsets.all(12),
                  constraints: const BoxConstraints(maxWidth: 560),
                  decoration: BoxDecoration(
                    color: m.isUser ? TwiggyTheme.primary.withValues(alpha: 0.2) : TwiggyTheme.surface,
                    borderRadius: BorderRadius.circular(8),
                  ),
                  child: Text(m.text.isEmpty && _streaming ? 'Thinking...' : m.text, style: const TextStyle(height: 1.5)),
                ),
              );
            },
          ),
        ),
        const SizedBox(height: 10),
        Row(
          children: [
            Expanded(
              child: TextField(
                controller: _chatCtrl,
                onSubmitted: _askGroupGenie,
                decoration: InputDecoration(
                  hintText: 'Ask Genie what is safe for you at ${_restaurantName.isEmpty ? "this restaurant" : _restaurantName}...',
                ),
              ),
            ),
            const SizedBox(width: 8),
            ElevatedButton.icon(
              onPressed: _streaming ? null : () => _askGroupGenie(_chatCtrl.text),
              icon: const Icon(LucideIcons.send, size: 15),
              label: const Text('Ask'),
            ),
          ],
        ),
      ],
    );
  }

  Widget _buildMenuTab() {
    if (_loadingMenu) {
      return ListView.separated(
        itemCount: 7,
        separatorBuilder: (_, __) => const SizedBox(height: 10),
        itemBuilder: (_, __) => _shimmerBox(height: 76),
      );
    }
    if (_menuError != null) {
      return Center(
        child: Card(
          child: Padding(
            padding: const EdgeInsets.all(20),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                const Icon(LucideIcons.alertTriangle, color: TwiggyTheme.primary, size: 28),
                const SizedBox(height: 10),
                Text(_menuError!, textAlign: TextAlign.center, style: const TextStyle(color: TwiggyTheme.muted)),
                const SizedBox(height: 14),
                ElevatedButton.icon(
                  onPressed: _loadGroupAndMenu,
                  icon: const Icon(LucideIcons.refreshCw, size: 15),
                  label: const Text('Retry Loading Menu'),
                ),
              ],
            ),
          ),
        ),
      );
    }
    if (_menu.isEmpty) {
      return Center(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            const Icon(LucideIcons.utensilsCrossed, color: TwiggyTheme.muted, size: 28),
            const SizedBox(height: 8),
            const Text('No dishes found for this restaurant.', style: TextStyle(color: TwiggyTheme.muted)),
            const SizedBox(height: 10),
            OutlinedButton(onPressed: _loadGroupAndMenu, child: const Text('Reload')),
          ],
        ),
      );
    }
    return ListView.separated(
      itemCount: _menu.length,
      separatorBuilder: (_, __) => const SizedBox(height: 8),
      itemBuilder: (_, i) {
        final d = _menu[i];
        final dishId = d['id'].toString();
        final safe = _isDishSafeForFriend(d);
        final busy = _addingDishId == dishId;
        final allergens = ((d['allergens'] as List<dynamic>?) ?? []).join(', ');
        return Card(
          child: ListTile(
            title: Row(
              children: [
                Expanded(child: Text('${d['name']}', style: const TextStyle(fontWeight: FontWeight.w600))),
                Text('Rs.${d['price']}', style: TwiggyTheme.mono(size: 13, color: TwiggyTheme.gold)),
              ],
            ),
            subtitle: Text(
              '$dishId • ${d['veg_type']}${d['jain_friendly'] == true ? " • Jain" : ""} • Spice ${d['spice_level']}/5'
              '${allergens.isNotEmpty ? " • Allergens: $allergens" : ""}',
              style: TwiggyTheme.mono(size: 11, color: TwiggyTheme.muted),
            ),
            trailing: ElevatedButton.icon(
              style: ElevatedButton.styleFrom(
                backgroundColor: safe ? TwiggyTheme.primary : TwiggyTheme.surfaceAlt,
                padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
              ),
              onPressed: busy ? null : () => _addDishToGroup(d),
              icon: Icon(busy ? LucideIcons.clock : (safe ? LucideIcons.plus : LucideIcons.ban), size: 14),
              label: Text(busy ? 'Adding...' : (safe ? 'Add' : 'Blocked'), style: const TextStyle(fontSize: 12)),
            ),
          ),
        );
      },
    );
  }

  Widget _buildRightPanel() {
    return ListView(
      children: [
        Card(
          child: Padding(
            padding: const EdgeInsets.all(14),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Row(
                  children: [
                    Icon(LucideIcons.userCheck, size: 16, color: TwiggyTheme.gold),
                    SizedBox(width: 8),
                    Text('Your Group Profile & Guardrails', style: TextStyle(fontWeight: FontWeight.w700)),
                  ],
                ),
                const SizedBox(height: 10),
                TextField(controller: _nameCtrl, decoration: const InputDecoration(labelText: 'Your Name', isDense: true)),
                const SizedBox(height: 8),
                DropdownButtonFormField<String>(
                  initialValue: _diet,
                  decoration: const InputDecoration(labelText: 'Your Diet', isDense: true),
                  items: _diets.map((d) => DropdownMenuItem(value: d, child: Text(d.toUpperCase()))).toList(),
                  onChanged: (v) {
                    setState(() => _diet = v ?? _diet);
                    _syncFriendChatSession();
                  },
                ),
                const SizedBox(height: 10),
                const Text('Blocked Allergens (Red X = Strictly Excluded)', style: TextStyle(fontSize: 12, fontWeight: FontWeight.w600)),
                const SizedBox(height: 6),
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
                      label: Text(a.replaceAll('_', ' '), style: TwiggyTheme.mono(size: 11)),
                      selected: blocked,
                      selectedColor: TwiggyTheme.primary.withValues(alpha: 0.25),
                      side: BorderSide(color: blocked ? TwiggyTheme.primary : TwiggyTheme.muted.withValues(alpha: 0.25)),
                      onSelected: (s) {
                        setState(() => s ? _allergens.add(a) : _allergens.remove(a));
                        _syncFriendChatSession();
                      },
                    );
                  }).toList(),
                ),
              ],
            ),
          ),
        ),
        const SizedBox(height: 12),
        _buildLiveBasketCard(),
      ],
    );
  }

  Widget _buildLiveBasketCard() {
    if (_loadingBasket && _liveGroupData == null) {
      return Card(
        child: Padding(
          padding: const EdgeInsets.all(14),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              _shimmerBox(height: 18, width: 160, radius: 4),
              const SizedBox(height: 12),
              _shimmerBox(height: 44),
              const SizedBox(height: 8),
              _shimmerBox(height: 44),
            ],
          ),
        ),
      );
    }
    final participants = (_liveGroupData?['participants'] as Map<String, dynamic>?) ?? {};
    int groupTotal = 0;
    for (final raw in participants.values) {
      final items = ((raw as Map<String, dynamic>)['items'] as List<dynamic>?) ?? [];
      for (final it in items) {
        groupTotal += ((it['unitPrice'] ?? 0) as num).toInt() * ((it['quantity'] ?? 1) as num).toInt();
      }
    }
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(14),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                const Icon(LucideIcons.shoppingBag, size: 16, color: TwiggyTheme.primary),
                const SizedBox(width: 8),
                const Text('Live Group Basket (Auto-Sync)', style: TextStyle(fontWeight: FontWeight.w700)),
                const Spacer(),
                Text('Rs.$groupTotal', style: TwiggyTheme.mono(size: 13, color: TwiggyTheme.gold)),
              ],
            ),
            const SizedBox(height: 8),
            if (participants.isEmpty)
              const Text('No dishes added yet. Friends can add any dish from the menu!', style: TextStyle(color: TwiggyTheme.muted, fontSize: 13))
            else
              ...participants.entries.map((entry) {
                final pid = entry.key;
                final p = entry.value as Map<String, dynamic>;
                final isMine = pid == _myEffectiveParticipantId;
                final items = (p['items'] as List<dynamic>?) ?? [];
                return Container(
                  margin: const EdgeInsets.only(bottom: 10),
                  padding: const EdgeInsets.all(10),
                  decoration: BoxDecoration(
                    color: TwiggyTheme.surfaceAlt,
                    borderRadius: BorderRadius.circular(8),
                    border: Border.all(
                      color: (isMine ? TwiggyTheme.gold : TwiggyTheme.muted).withValues(alpha: 0.25),
                    ),
                  ),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Row(
                        children: [
                          Text('${p['name']} (${p['diet']})', style: const TextStyle(fontWeight: FontWeight.w600, fontSize: 13)),
                          const Spacer(),
                          if (isMine)
                            Text('Your items', style: TwiggyTheme.mono(size: 10, color: TwiggyTheme.gold))
                          else
                            Row(
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                const Icon(LucideIcons.lock, size: 11, color: TwiggyTheme.muted),
                                const SizedBox(width: 4),
                                Text('Owner only', style: TwiggyTheme.mono(size: 10, color: TwiggyTheme.muted)),
                              ],
                            ),
                        ],
                      ),
                      const SizedBox(height: 6),
                      for (final rawItem in items)
                        Padding(
                          padding: const EdgeInsets.only(bottom: 4),
                          child: Row(
                            children: [
                              Expanded(
                                child: Text(
                                  '${rawItem['dishName']} x${rawItem['quantity']} (Rs.${rawItem['unitPrice']})',
                                  style: TwiggyTheme.mono(size: 11, color: TwiggyTheme.textPrimary),
                                ),
                              ),
                              if (isMine) ...[
                                IconButton(
                                  visualDensity: VisualDensity.compact,
                                  tooltip: 'Reduce quantity',
                                  onPressed: _addingDishId != null
                                      ? null
                                      : () => _addDishToGroup(
                                            {'id': rawItem['dishId'], 'name': rawItem['dishName'], 'price': rawItem['unitPrice']},
                                            delta: -1,
                                          ),
                                  icon: const Icon(LucideIcons.minus, size: 14, color: TwiggyTheme.primary),
                                ),
                                IconButton(
                                  visualDensity: VisualDensity.compact,
                                  tooltip: 'Increase quantity',
                                  onPressed: _addingDishId != null
                                      ? null
                                      : () => _addDishToGroup(
                                            {'id': rawItem['dishId'], 'name': rawItem['dishName'], 'price': rawItem['unitPrice']},
                                            delta: 1,
                                          ),
                                  icon: const Icon(LucideIcons.plus, size: 14, color: TwiggyTheme.gold),
                                ),
                              ],
                            ],
                          ),
                        ),
                    ],
                  ),
                );
              }),
            if (_isHost && participants.isNotEmpty && _liveGroupData?['status']?.toString() != 'PLACED') ...[
              const SizedBox(height: 10),
              SizedBox(
                width: double.infinity,
                child: ElevatedButton.icon(
                  onPressed: _checkingOutGroup ? null : _checkoutGroupOrder,
                  icon: const Icon(LucideIcons.checkCircle, size: 15),
                  label: Text(_checkingOutGroup ? 'Preparing Preview...' : 'Host Checkout & Place Group Order'),
                ),
              ),
            ] else if (_liveGroupData?['status']?.toString() == 'PLACED') ...[
              const SizedBox(height: 8),
              Text('Group order has been placed!', style: TwiggyTheme.mono(size: 12, color: TwiggyTheme.gold)),
            ],
          ],
        ),
      ),
    );
  }
}
