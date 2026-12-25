import 'dart:convert';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:lucide_icons_flutter/lucide_icons.dart';
import '../core/api_client.dart';
import '../core/theme.dart';

/// Dedicated Settings page housing:
/// 1) Shared Group Order link creation + clear step-by-step usage guide
/// 2) Remote MCP Server endpoint, personal Bearer token, and setup steps for Cursor / Claude Desktop / Inspector
class SettingsScreen extends StatefulWidget {
  final TwiggyApiClient api;
  final String? activeRestaurantId;

  const SettingsScreen({super.key, required this.api, this.activeRestaurantId});

  @override
  State<SettingsScreen> createState() => _SettingsScreenState();
}

class _SettingsScreenState extends State<SettingsScreen> {
  String _mcpToken = '';
  bool _loadingToken = true;

  String _selectedRestaurantId = 'R001';
  String? _groupShareUrl;
  String? _groupRouteName;
  bool _creatingGroup = false;
  String? _groupError;
  List<(String, String)> _restaurants = [
    ('R001', 'R001 — Chaat Hub 1 (Bengaluru)'),
    ('R002', 'R002 — Dosa Express 2 (Mumbai)'),
    ('R003', 'R003 — Royal Point 3 (Delhi)'),
    ('R004', 'R004 — Royal Corner 4 (Hyderabad)'),
    ('R005', 'R005 — Tadka Junction 5 (Pune)'),
    ('R006', 'R006 — Sweet House 6 (Chennai)'),
  ];

  @override
  void initState() {
    super.initState();
    if (widget.activeRestaurantId != null && widget.activeRestaurantId!.isNotEmpty) {
      _selectedRestaurantId = widget.activeRestaurantId!;
    }
    _loadMcpToken();
    _loadExistingGroup();
    _loadCityRestaurants();
  }

  Future<void> _loadCityRestaurants() async {
    try {
      final list = await widget.api.searchRestaurants(openOnly: true);
      if (list.isNotEmpty && mounted) {
        final mapped = list
            .take(12)
            .map((r) => (
                  r['id'].toString(),
                  '${r['id']} — ${r['name']} (${r['cuisine']} • ${r['city']})',
                ))
            .toList();
        setState(() {
          _restaurants = mapped;
          if (!mapped.any((e) => e.$1 == _selectedRestaurantId)) {
            _selectedRestaurantId = mapped.first.$1;
          }
        });
      }
    } catch (_) {}
  }

  Future<void> _loadExistingGroup() async {
    try {
      final res = await widget.api.getActiveGroupOrder();
      if (res['active'] == true && mounted) {
        final sharePath = res['share_path']?.toString() ?? '';
        final group = res['group'] as Map<String, dynamic>?;
        setState(() {
          if (group != null && group['restaurantId'] != null) {
            _selectedRestaurantId = group['restaurantId'].toString();
          }
          _groupShareUrl = '${Uri.base.origin}$sharePath';
          _groupRouteName = sharePath.startsWith('/#') ? sharePath.substring(2) : sharePath;
        });
      }
    } catch (_) {}
  }

  Future<void> _loadMcpToken() async {
    setState(() => _loadingToken = true);
    try {
      final tok = await widget.api.mintPersonalMcpToken();
      if (mounted) {
        setState(() {
          _mcpToken = tok ?? widget.api.bearerToken ?? '';
          _loadingToken = false;
        });
      }
    } catch (_) {
      if (mounted) {
        setState(() {
          _mcpToken = widget.api.bearerToken ?? '';
          _loadingToken = false;
        });
      }
    }
  }

  Future<void> _createGroupOrder() async {
    setState(() {
      _creatingGroup = true;
      _groupError = null;
    });
    try {
      final res = await widget.api.createGroupOrder(_selectedRestaurantId);
      final sharePath = res['share_path']?.toString() ?? '';
      final fullUrl = '${Uri.base.origin}$sharePath';
      final routeName = sharePath.startsWith('/#') ? sharePath.substring(2) : sharePath;
      if (mounted) {
        setState(() {
          _groupShareUrl = fullUrl;
          _groupRouteName = routeName;
          _creatingGroup = false;
        });
      }
    } catch (e) {
      if (mounted) {
        setState(() {
          _groupError = e.toString();
          _creatingGroup = false;
        });
      }
    }
  }

  void _copy(String text, String label) {
    Clipboard.setData(ClipboardData(text: text));
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('$label copied to clipboard')));
  }

  @override
  Widget build(BuildContext context) {
    final mcpUrl = '${widget.api.baseUrl}/mcp';
    final cursorConfig = const JsonEncoder.withIndent('  ').convert({
      'mcpServers': {
        'twiggy-genie': {
          'url': mcpUrl,
          'headers': {'Authorization': 'Bearer $_mcpToken'},
        }
      }
    });
    final claudeCmd = 'npx mcp-remote $mcpUrl --header "Authorization: Bearer $_mcpToken"';

    return Scaffold(
      appBar: AppBar(
        backgroundColor: TwiggyTheme.bg,
        surfaceTintColor: Colors.transparent,
        title: const Row(
          children: [
            Icon(LucideIcons.layoutGrid, color: TwiggyTheme.gold, size: 20),
            SizedBox(width: 8),
            Text('Additional Features', style: TextStyle(fontWeight: FontWeight.w700)),
          ],
        ),
      ),
      body: Center(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 960),
          child: ListView(
            padding: const EdgeInsets.all(20),
            children: [
              // === SECTION 1: GROUP ORDERS ===
              Card(
                child: Padding(
                  padding: const EdgeInsets.all(20),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      const Row(
                        children: [
                          Icon(LucideIcons.users, color: TwiggyTheme.gold, size: 20),
                          SizedBox(width: 10),
                          Text('1. Shared Group Orders (Order Together with Friends)',
                              style: TextStyle(fontSize: 18, fontWeight: FontWeight.w700)),
                        ],
                      ),
                      const SizedBox(height: 8),
                      const Text(
                        'Use a Group Order link when ordering with friends or teammates. Everyone adds their own dishes from their own browser — with their own diet and allergen guardrails checked automatically — synced live via Cloud Firestore.',
                        style: TextStyle(color: TwiggyTheme.muted, height: 1.5),
                      ),
                      const SizedBox(height: 14),
                      _stepItem('Step 1', 'Select a restaurant below and click "Generate Shareable Link".'),
                      _stepItem('Step 2', 'Copy the full HTTPS link and send it to friends on WhatsApp, Slack, or chat.'),
                      _stepItem('Step 3', 'Each friend opens the link, picks their name, diet, and blocked allergens, and adds dishes.'),
                      _stepItem('Step 4', 'Click "Open Group Room" to watch everyone\'s items update live in one combined group order.'),
                      const SizedBox(height: 16),
                      Wrap(
                        spacing: 12,
                        runSpacing: 12,
                        crossAxisAlignment: WrapCrossAlignment.center,
                        children: [
                          if (widget.activeRestaurantId != null && widget.activeRestaurantId!.isNotEmpty)
                            Container(
                              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                              decoration: BoxDecoration(
                                color: TwiggyTheme.surfaceAlt,
                                borderRadius: BorderRadius.circular(8),
                                border: Border.all(color: TwiggyTheme.gold.withValues(alpha: 0.4)),
                              ),
                              child: Text(
                                'Active Cart Restaurant: ${widget.activeRestaurantId} (your existing cart items will be included automatically)',
                                style: TwiggyTheme.mono(size: 11, color: TwiggyTheme.gold),
                              ),
                            )
                          else
                            SizedBox(
                              width: 340,
                              child: DropdownButtonFormField<String>(
                                key: ValueKey(_selectedRestaurantId),
                                initialValue: _restaurants.any((r) => r.$1 == _selectedRestaurantId)
                                    ? _selectedRestaurantId
                                    : _restaurants.first.$1,
                                decoration: const InputDecoration(labelText: 'Restaurant for Group Order', isDense: true),
                                items: _restaurants
                                    .map((r) => DropdownMenuItem(value: r.$1, child: Text(r.$2, overflow: TextOverflow.ellipsis)))
                                    .toList(),
                                onChanged: (v) => setState(() => _selectedRestaurantId = v ?? _restaurants.first.$1),
                              ),
                            ),
                          ElevatedButton.icon(
                            onPressed: _creatingGroup ? null : _createGroupOrder,
                            icon: Icon(_groupShareUrl == null ? LucideIcons.link : LucideIcons.refreshCw, size: 16),
                            label: Text(_creatingGroup
                                ? 'Syncing...'
                                : (_groupShareUrl == null ? 'Generate Shareable Link' : 'Sync Cart to Active Group')),
                          ),
                        ],
                      ),
                      if (_groupError != null) ...[
                        const SizedBox(height: 10),
                        Text('Error: $_groupError', style: const TextStyle(color: TwiggyTheme.primary, fontSize: 13)),
                      ],
                      if (_groupShareUrl != null) ...[
                        const SizedBox(height: 16),
                        const Text('Your Active Group Share URL:', style: TextStyle(fontWeight: FontWeight.w600)),
                        const SizedBox(height: 6),
                        Container(
                          width: double.infinity,
                          padding: const EdgeInsets.all(12),
                          decoration: BoxDecoration(
                            color: TwiggyTheme.surfaceAlt,
                            borderRadius: BorderRadius.circular(8),
                            border: Border.all(color: TwiggyTheme.gold.withValues(alpha: 0.45)),
                          ),
                          child: SelectableText(_groupShareUrl!, style: TwiggyTheme.mono(size: 13, color: TwiggyTheme.gold)),
                        ),
                        const SizedBox(height: 10),
                        Wrap(
                          spacing: 10,
                          children: [
                            OutlinedButton.icon(
                              onPressed: () => _copy(_groupShareUrl!, 'Group Order URL'),
                              icon: const Icon(LucideIcons.copy, size: 15),
                              label: const Text('Copy Full Link'),
                            ),
                            ElevatedButton.icon(
                              onPressed: () {
                                if (_groupRouteName != null) {
                                  Navigator.of(context).pushNamed(_groupRouteName!);
                                }
                              },
                              icon: const Icon(LucideIcons.externalLink, size: 15),
                              label: const Text('Open Group Room'),
                            ),
                          ],
                        ),
                      ],
                    ],
                  ),
                ),
              ),

              const SizedBox(height: 20),

              // === SECTION 2: REMOTE MCP TOKEN ===
              Card(
                child: Padding(
                  padding: const EdgeInsets.all(20),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      const Row(
                        children: [
                          Icon(LucideIcons.keyRound, color: TwiggyTheme.gold, size: 20),
                          SizedBox(width: 10),
                          Text('2. Remote MCP Server & Personal Bearer Token',
                              style: TextStyle(fontSize: 18, fontWeight: FontWeight.w700)),
                        ],
                      ),
                      const SizedBox(height: 8),
                      const Text(
                        'MCP (Model Context Protocol) lets external AI assistants — like Cursor, Claude Desktop, or MCP Inspector — securely call Twiggy\'s 8 ordering tools on your behalf. Any dish added by an external AI client appears in your live cart here.',
                        style: TextStyle(color: TwiggyTheme.muted, height: 1.5),
                      ),
                      const SizedBox(height: 14),
                      _stepItem('Step 1', 'Copy your personal Bearer token or the ready-made JSON config below.'),
                      _stepItem('Step 2', 'In Cursor: open Settings -> MCP -> Add Server, and paste the JSON snippet into mcp.json.'),
                      _stepItem('Step 3', 'In MCP Inspector: select "Streamable HTTP", enter the Endpoint URL below, and paste your Bearer token under Authorization header.'),
                      const SizedBox(height: 16),

                      const Text('MCP Endpoint URL (Streamable HTTP)', style: TextStyle(fontWeight: FontWeight.w600)),
                      const SizedBox(height: 6),
                      _codeBox(mcpUrl, onCopy: () => _copy(mcpUrl, 'MCP Endpoint URL')),

                      const SizedBox(height: 14),
                      const Text('Your Personal Bearer Token', style: TextStyle(fontWeight: FontWeight.w600)),
                      const SizedBox(height: 6),
                      _codeBox(
                        _loadingToken ? 'Loading token...' : _mcpToken,
                        onCopy: _mcpToken.isEmpty ? null : () => _copy(_mcpToken, 'MCP Bearer Token'),
                      ),

                      const SizedBox(height: 14),
                      const Text('Cursor / MCP Client Config (mcp.json)', style: TextStyle(fontWeight: FontWeight.w600)),
                      const SizedBox(height: 6),
                      _codeBox(cursorConfig, onCopy: () => _copy(cursorConfig, 'Cursor MCP JSON')),

                      const SizedBox(height: 14),
                      const Text('Claude Desktop Bridge Command', style: TextStyle(fontWeight: FontWeight.w600)),
                      const SizedBox(height: 6),
                      _codeBox(claudeCmd, onCopy: () => _copy(claudeCmd, 'Claude Desktop command')),
                    ],
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _stepItem(String label, String text) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 6),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Container(
            padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 2),
            decoration: BoxDecoration(
              color: TwiggyTheme.primary.withValues(alpha: 0.2),
              borderRadius: BorderRadius.circular(4),
              border: Border.all(color: TwiggyTheme.primary.withValues(alpha: 0.6)),
            ),
            child: Text(label, style: TwiggyTheme.mono(size: 11, color: TwiggyTheme.textPrimary)),
          ),
          const SizedBox(width: 10),
          Expanded(child: Text(text, style: const TextStyle(fontSize: 13, height: 1.45))),
        ],
      ),
    );
  }

  Widget _codeBox(String content, {VoidCallback? onCopy}) {
    return Container(
      width: double.infinity,
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: TwiggyTheme.surfaceAlt,
        borderRadius: BorderRadius.circular(8),
        border: Border.all(color: TwiggyTheme.muted.withValues(alpha: 0.2)),
      ),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Expanded(child: SelectableText(content, style: TwiggyTheme.mono(size: 11, color: TwiggyTheme.gold))),
          if (onCopy != null)
            IconButton(
              tooltip: 'Copy',
              onPressed: onCopy,
              icon: const Icon(LucideIcons.copy, size: 16, color: TwiggyTheme.muted),
            ),
        ],
      ),
    );
  }
}
