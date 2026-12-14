import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";

test("frontend defines only local PayShield API configuration", async () => {
  const source = await readFile(new URL("../src/main.jsx", import.meta.url), "utf8");

  assert.match(source, /VITE_API_BASE_URL/);
  assert.match(source, /Idempotency-Key/);
  assert.doesNotMatch(source, /stripe|paypal|square/i);
});

test("payment UI does not request prohibited financial secrets", async () => {
  const source = await readFile(new URL("../src/main.jsx", import.meta.url), "utf8");

  assert.doesNotMatch(source, /cvv|cardNumber|bankPassword/i);
  assert.match(source, /tok_test_approved/);
  assert.match(source, /Local simulator only/i);
});
