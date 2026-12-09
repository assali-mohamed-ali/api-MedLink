import assert from "node:assert/strict";
import test from "node:test";
import { decideDisclosure } from "./check-pr-ai-policy.mjs";
import { AI_USED, NO_AI, REVIEWED } from "./validate-ai-disclosure.mjs";

const bot = { id: 49699333, login: "dependabot[bot]", type: "Bot" };
const pr = {
  user: bot, commits: 1,
  head: { sha: "fixture-head", repo: { id: 10 } },
  base: { ref: "master", repo: { id: 10 } },
};
const commit = {
  sha: "fixture-head", author: bot,
  commit: { verification: { verified: true, reason: "valid" } },
};

test("signed Dependabot-only PR can omit the human template", () => {
  assert.equal(decideDisclosure(pr, [commit]).ok, true);
});

test("spoofed author, foreign fork and non-master target cannot be exempt", () => {
  assert.equal(decideDisclosure({ ...pr, user: { ...bot, id: 99 } }, [commit]).ok, false);
  assert.equal(decideDisclosure({ ...pr, head: { ...pr.head, repo: { id: 11 } } }, [commit]).ok, false);
  assert.equal(decideDisclosure({ ...pr, base: { ...pr.base, ref: "prod" } }, [commit]).ok, false);
});

test("unsigned, mixed, incomplete or mismatched commit evidence cannot be exempt", () => {
  for (const commits of [[], [{ ...commit, sha: "stale" }], [{ ...commit, commit: {} }],
    [{ ...commit, author: { ...bot, id: 99 } }]]) {
    assert.equal(decideDisclosure(pr, commits).ok, false);
  }
  assert.equal(decideDisclosure({ ...pr, commits: 2 }, [commit]).ok, false);
});

test("AI disclosures still require an explicit human acknowledgment", () => {
  const body = `## Utilisation de l'IA\n- [ ] ${NO_AI}\n- [x] ${AI_USED}\n- [ ] ${REVIEWED}`;
  assert.equal(decideDisclosure({ ...pr, body }, [commit]).ok, false);
  assert.equal(decideDisclosure({ ...pr, body: body.replace(`[ ] ${REVIEWED}`, `[x] ${REVIEWED}`) }).ok, true);
});
