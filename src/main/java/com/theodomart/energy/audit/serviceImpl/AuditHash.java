package com.theodomart.energy.audit.serviceImpl;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The chain's arithmetic (DESIGN 6.2): {@code hash = SHA-256(prev_hash || canonical_json(row without hash))}, as
 * lower-case hex. The same function checks the chain (M7-05), so whatever a row is stored as, it must canonicalise
 * to the same bytes when read back.
 * <p>
 * Canonical JSON here: object keys sorted, no whitespace, strings escaped by Jackson, numbers as written. JSONB keeps
 * numbers exactly and reorders keys, and sorting undoes the reordering. Times are ISO-8601 UTC at microsecond
 * precision, which is what TIMESTAMPTZ stores, so a time read back prints the same.
 */
public final class AuditHash {

	/** The first row's previous hash. */
	public static final String GENESIS = "0".repeat(64);

	private AuditHash() {
	}

	public static String of(ObjectMapper json, String prevHash, UUID id, UUID actorId, String action,
			String targetType, UUID targetId, JsonNode payload, Instant occurredAt) {
		Map<String, String> row = new TreeMap<>();
		row.put("action", quote(json, action));
		row.put("actorId", actorId == null ? "null" : quote(json, actorId.toString()));
		row.put("id", quote(json, id.toString()));
		row.put("occurredAt", quote(json, occurredAt.toString()));
		row.put("payload", canonical(json, payload));
		row.put("prevHash", quote(json, prevHash));
		row.put("targetId", quote(json, targetId.toString()));
		row.put("targetType", quote(json, targetType));
		return sha256Hex(prevHash + object(json, row));
	}

	static String canonical(ObjectMapper json, JsonNode node) {
		if (node.isObject()) {
			Map<String, String> fields = new TreeMap<>();
			node.properties().forEach(field -> fields.put(field.getKey(), canonical(json, field.getValue())));
			return object(json, fields);
		}
		if (node.isArray()) {
			List<String> items = new ArrayList<>();
			node.values().forEach(item -> items.add(canonical(json, item)));
			return "[" + String.join(",", items) + "]";
		}
		if (node.isString()) {
			return quote(json, node.asString());
		}
		// Numbers, booleans and null print as JSON already.
		return node.toString();
	}

	private static String object(ObjectMapper json, Map<String, String> sortedFields) {
		List<String> parts = new ArrayList<>();
		sortedFields.forEach((key, value) -> parts.add(quote(json, key) + ":" + value));
		return "{" + String.join(",", parts) + "}";
	}

	private static String quote(ObjectMapper json, String text) {
		return json.writeValueAsString(text);
	}

	private static String sha256Hex(String text) {
		try {
			return HexFormat.of()
				.formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("Every Java runtime has SHA-256", ex);
		}
	}

}
