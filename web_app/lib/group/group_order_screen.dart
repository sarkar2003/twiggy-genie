import 'dart:convert';
import 'package:cloud_firestore/cloud_firestore.dart';
import 'package:flutter/material.dart';
import 'package:http/http.dart' as http;
import 'package:lucide_icons_flutter/lucide_icons.dart';
import 'package:shimmer/shimmer.dart';
import '../core/api_client.dart';
import '../core/theme.dart';

/// Shared-link Group Order screen (/#/group/<groupId>) backed by live Cloud Firestore snapshots.
class GroupOrderScreen extends StatefulWidget {
  final String groupId;
  final TwiggyApiClient api;

  const GroupOrderScreen({super.key, required this.groupId, required this.api});

  @override
  State<GroupOrderScreen> createState() => _GroupOrderScreenState();
}

class _GroupOrderScreenState extends State<GroupOrderScreen> {
  final TextEditingController _nameCtrl = TextEditingController(text: 'Friend');
  final TextEditingController _dishCtrl = TextEditingController(text: 'D0001');
  String _diet = 'veg';
  final Set<String> _allergens = {};
  String? _statusMsg;

  static const _diets = ['veg', 'jain', 'eggetarian', 'nonveg'];
  static const _allAllergens = ['peanut', 'tree_nut', 'dairy', 'egg', 'soy', 'gluten', 'shellfish'];

  Future<void> _addItem() async {
    setState(() => _statusMsg = null);
    try {
      final res = await http.post(
        Uri.parse('${widget.api.baseUrl}/api/groups/${widget.groupId}/public'),
        headers: {'Content-Type': 'application/json'},
        body: jsonEncode({
          'participant_name': _nameCtrl.text.trim(),
          'diet': _diet,
          'allergens': _allergens.toList(),
          'dish_id': _dishCtrl.text.trim(),
          'quantity': 1,
        }),
      );
      if (res.statusCode >= 400) {
        setState(() => _statusMsg = 'Guardrail blocked: ${res.body}');
      } else {
        setState(() => _statusMsg = 'Item added to group order.');
      }
    } catch (e) {
      setState(() => _statusMsg = 'Error: $e');
    }
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        backgroundColor: TwiggyTheme.bg,
        title: Row(
          children: [
            const Icon(LucideIcons.users, color: TwiggyTheme.gold, size: 20),
            const SizedBox(width: 8),
            Text('GROUP ORDER • ${widget.groupId}', style: TwiggyTheme.mono(size: 14, color: TwiggyTheme.gold)),
          ],
        ),
      ),
      body: Center(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 900),
          child: Padding(
            padding: const EdgeInsets.all(16),
            child: StreamBuilder<DocumentSnapshot<Map<String, dynamic>>>(
              stream: FirebaseFirestore.instance.collection('groupOrders').doc(widget.groupId).snapshots(),
              builder: (context, snap) {
                if (snap.connectionState == ConnectionState.waiting) {
                  return Shimmer.fromColors(
                    baseColor: TwiggyTheme.surface,
                    highlightColor: const Color(0xFF333333),
                    child: Container(height: 180, decoration: BoxDecoration(color: TwiggyTheme.surface, borderRadius: BorderRadius.circular(8))),
                  );
                }
                final data = snap.data?.data();
                final participants = (data?['participants'] as Map<String, dynamic>?) ?? {};
                return ListView(
                  children: [
                    Card(
                      child: Padding(
                        padding: const EdgeInsets.all(16),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              data == null
                                  ? 'Group ${widget.groupId} (connect backend to sync Firestore)'
                                  : '${data['restaurantName']} (${data['restaurantId']}) • ${data['status']}',
                              style: const TextStyle(fontSize: 18, fontWeight: FontWeight.w700),
                            ),
                            const SizedBox(height: 12),
                            Row(
                              children: [
                                Expanded(child: TextField(controller: _nameCtrl, decoration: const InputDecoration(labelText: 'Your Name', isDense: true))),
                                const SizedBox(width: 12),
                                Expanded(child: TextField(controller: _dishCtrl, decoration: const InputDecoration(labelText: 'Dish ID (e.g. D0001)', isDense: true))),
                                const SizedBox(width: 12),
                                SizedBox(
                                  width: 150,
                                  child: DropdownButtonFormField<String>(
                                    initialValue: _diet,
                                    decoration: const InputDecoration(labelText: 'Diet', isDense: true),
                                    items: _diets.map((d) => DropdownMenuItem(value: d, child: Text(d.toUpperCase()))).toList(),
                                    onChanged: (v) => setState(() => _diet = v ?? _diet),
                                  ),
                                ),
                              ],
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
                                  onSelected: (s) => setState(() => s ? _allergens.add(a) : _allergens.remove(a)),
                                );
                              }).toList(),
                            ),
                            const SizedBox(height: 12),
                            ElevatedButton.icon(
                              onPressed: _addItem,
                              icon: const Icon(LucideIcons.plus, size: 16),
                              label: const Text('Add Dish to Group Order'),
                            ),
                            if (_statusMsg != null) ...[
                              const SizedBox(height: 8),
                              Text(_statusMsg!, style: TwiggyTheme.mono(size: 12, color: TwiggyTheme.gold)),
                            ],
                          ],
                        ),
                      ),
                    ),
                    const SizedBox(height: 12),
                    Card(
                      child: Padding(
                        padding: const EdgeInsets.all(16),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            const Text('Live Participants (Firestore Stream)', style: TextStyle(fontWeight: FontWeight.w700)),
                            const SizedBox(height: 8),
                            if (participants.isEmpty)
                              const Text('No items added yet.', style: TextStyle(color: TwiggyTheme.muted))
                            else
                              ...participants.values.map((raw) {
                                final p = raw as Map<String, dynamic>;
                                final items = (p['items'] as List<dynamic>?) ?? [];
                                return ListTile(
                                  dense: true,
                                  contentPadding: EdgeInsets.zero,
                                  title: Text('${p['name']} (${p['diet']})'),
                                  subtitle: Text(items.map((i) => '${i['dishName']} x${i['quantity']}').join(', '), style: TwiggyTheme.mono(size: 11)),
                                );
                              }),
                          ],
                        ),
                      ),
                    ),
                  ],
                );
              },
            ),
          ),
        ),
      ),
    );
  }
}
