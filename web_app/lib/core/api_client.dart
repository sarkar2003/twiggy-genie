import 'dart:async';
import 'dart:convert';
import 'package:http/http.dart' as http;

class TwiggyApiClient {
  final String baseUrl;
  String? bearerToken;

  TwiggyApiClient({this.baseUrl = const String.fromEnvironment('API_BASE', defaultValue: 'http://localhost:7860')});

  static const _reqTimeout = Duration(seconds: 12);

  Map<String, String> _headers() => {
        'Content-Type': 'application/json',
        if (bearerToken != null) 'Authorization': 'Bearer $bearerToken',
      };

  Future<String> mintSessionToken({
    required String diet,
    required List<String> allergens,
    required String city,
    int? budget,
    String? address,
  }) async {
    final res = await http
        .post(
          Uri.parse('$baseUrl/api/eval/token'),
          headers: {'Content-Type': 'application/json'},
          body: jsonEncode({
            'diet': diet,
            'allergens': allergens,
            'city': city,
            if (budget != null) 'budget': budget,
            if (address != null && address.trim().isNotEmpty) 'address': address.trim(),
          }),
        )
        .timeout(_reqTimeout);
    if (res.statusCode >= 400) throw Exception('Auth failed: ${res.body}');
    final data = jsonDecode(res.body) as Map<String, dynamic>;
    bearerToken = data['token'] as String;
    return bearerToken!;
  }

  Future<Map<String, dynamic>> updateProfile({
    required String diet,
    required List<String> allergens,
    required String city,
    int? budget,
    String? address,
  }) async {
    final res = await http
        .put(
          Uri.parse('$baseUrl/api/profile'),
          headers: _headers(),
          body: jsonEncode({
            'diet': diet,
            'allergens': allergens,
            'city': city,
            if (address != null && address.trim().isNotEmpty) 'address': address.trim(),
            if (budget != null && budget > 0) 'budget': budget else 'clear_budget': true,
          }),
        )
        .timeout(_reqTimeout);
    if (res.statusCode >= 400) throw Exception('Profile update failed: ${res.body}');
    return jsonDecode(res.body) as Map<String, dynamic>;
  }

  Future<Map<String, dynamic>?> getProfile() async {
    final res = await http.get(Uri.parse('$baseUrl/api/profile'), headers: _headers()).timeout(_reqTimeout);
    if (res.statusCode >= 400) return null;
    return jsonDecode(res.body) as Map<String, dynamic>;
  }

  Future<String?> mintPersonalMcpToken() async {
    final res = await http
        .post(Uri.parse('$baseUrl/api/auth/mcp-token'), headers: _headers())
        .timeout(_reqTimeout);
    if (res.statusCode >= 400) return bearerToken;
    final data = jsonDecode(res.body) as Map<String, dynamic>;
    return data['token'] as String? ?? bearerToken;
  }

  Future<Map<String, dynamic>> getContext() async {
    final res = await http.get(Uri.parse('$baseUrl/api/context'), headers: _headers()).timeout(_reqTimeout);
    if (res.statusCode >= 400) return {};
    return jsonDecode(res.body) as Map<String, dynamic>;
  }

  Future<Map<String, dynamic>> getCart() async {
    final res = await http.get(Uri.parse('$baseUrl/api/cart'), headers: _headers()).timeout(_reqTimeout);
    if (res.statusCode >= 400) return {'items': [], 'subtotal_rupees': 0};
    return jsonDecode(res.body) as Map<String, dynamic>;
  }

  Future<List<dynamic>> listOrders() async {
    final res = await http.get(Uri.parse('$baseUrl/api/orders'), headers: _headers()).timeout(_reqTimeout);
    if (res.statusCode >= 400) return [];
    return jsonDecode(res.body) as List<dynamic>;
  }

  Future<List<Map<String, dynamic>>> searchRestaurants({bool openOnly = true}) async {
    final res = await http
        .get(Uri.parse('$baseUrl/api/restaurants?openOnly=$openOnly'), headers: _headers())
        .timeout(_reqTimeout);
    if (res.statusCode >= 400) return [];
    final list = jsonDecode(res.body) as List<dynamic>;
    return list.map((e) => Map<String, dynamic>.from(e as Map)).toList();
  }

  Future<Map<String, dynamic>> getActiveGroupOrder() async {
    final res = await http.get(Uri.parse('$baseUrl/api/groups/active'), headers: _headers()).timeout(_reqTimeout);
    if (res.statusCode >= 400) return {'active': false};
    return jsonDecode(res.body) as Map<String, dynamic>;
  }

  Future<Map<String, dynamic>> createGroupOrder(String restaurantId) async {
    final res = await http
        .post(
          Uri.parse('$baseUrl/api/groups'),
          headers: _headers(),
          body: jsonEncode({'restaurant_id': restaurantId}),
        )
        .timeout(_reqTimeout);
    if (res.statusCode >= 400) throw Exception(res.body);
    return jsonDecode(res.body) as Map<String, dynamic>;
  }

  Future<Map<String, dynamic>> checkoutGroupOrder(String groupId) async {
    final res = await http
        .post(Uri.parse('$baseUrl/api/groups/$groupId/checkout'), headers: _headers())
        .timeout(_reqTimeout);
    if (res.statusCode >= 400) throw Exception(res.body);
    return jsonDecode(res.body) as Map<String, dynamic>;
  }

  Future<Map<String, dynamic>> placeGroupOrder(
    String groupId,
    String confirmationId, {
    bool highValueConfirmed = false,
  }) async {
    final res = await http
        .post(
          Uri.parse('$baseUrl/api/groups/$groupId/place'),
          headers: _headers(),
          body: jsonEncode({
            'confirmation_id': confirmationId,
            'high_value_confirmed': highValueConfirmed,
          }),
        )
        .timeout(_reqTimeout);
    if (res.statusCode >= 400) throw Exception(res.body);
    return jsonDecode(res.body) as Map<String, dynamic>;
  }

  Stream<Map<String, dynamic>> streamOrderEvents() async* {
    if (bearerToken == null) return;
    final req = http.Request('GET', Uri.parse('$baseUrl/api/orders/events'))
      ..headers.addAll(_headers());
    final client = http.Client();
    try {
      final resp = await client.send(req);
      if (resp.statusCode >= 400) return;
      await for (final line in resp.stream.transform(utf8.decoder).transform(const LineSplitter())) {
        if (line.startsWith('data:')) {
          final raw = line.substring(5).trim();
          if (raw.isEmpty) continue;
          try {
            yield jsonDecode(raw) as Map<String, dynamic>;
          } catch (_) {}
        }
      }
    } finally {
      client.close();
    }
  }

  Stream<({String event, Map<String, dynamic> data})> streamChat(String message, {String? sessionId}) async* {
    final req = http.Request('POST', Uri.parse('$baseUrl/api/chat/stream'))
      ..headers.addAll(_headers())
      ..body = jsonEncode({'message': message, if (sessionId != null) 'session_id': sessionId});

    final client = http.Client();
    try {
      final resp = await client.send(req).timeout(const Duration(seconds: 65));
      if (resp.statusCode >= 400) {
        final body = await resp.stream.bytesToString();
        yield (event: 'error', data: {'message': 'HTTP ${resp.statusCode}: $body'});
        return;
      }
      String currentEvent = 'message';
      await for (final line in resp.stream.transform(utf8.decoder).transform(const LineSplitter())) {
        if (line.startsWith('event:')) {
          currentEvent = line.substring(6).trim();
        } else if (line.startsWith('data:')) {
          final raw = line.substring(5).trim();
          if (raw.isEmpty) continue;
          try {
            yield (event: currentEvent, data: jsonDecode(raw) as Map<String, dynamic>);
          } catch (_) {
            yield (event: currentEvent, data: {'raw': raw});
          }
        }
      }
    } finally {
      client.close();
    }
  }
}
