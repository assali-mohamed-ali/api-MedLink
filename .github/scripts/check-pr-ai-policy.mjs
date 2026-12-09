import { readFileSync } from "node:fs";
import { pathToFileURL } from "node:url";
import { validateAiDisclosure } from "./validate-ai-disclosure.mjs";

const BOT_ID = 49699333;
const MAX_COMMITS = 100;

function isDependabot(user) {
  return user?.id === BOT_ID && user.login === "dependabot[bot]" && user.type === "Bot";
}

function candidate(pr) {
  return isDependabot(pr.user)
    && pr.base.ref === "master"
    && Number.isSafeInteger(pr.base.repo.id)
    && pr.head.repo?.id === pr.base.repo.id
    && Number.isSafeInteger(pr.commits)
    && pr.commits >= 1
    && pr.commits <= MAX_COMMITS
    && !pr.body?.includes("Utilisation de l'IA");
}

export function decideDisclosure(pr, commits = []) {
  if (candidate(pr)
      && commits.length === pr.commits
      && commits.at(-1)?.sha === pr.head.sha
      && commits.every(({ author, commit }) =>
        isDependabot(author) && commit?.verification?.verified === true
        && commit.verification.reason === "valid")) {
    return { ok: true, message: "Verified signed Dependabot-only dependency update." };
  }
  return validateAiDisclosure(pr.body);
}

async function main() {
  const { pull_request: pr } = JSON.parse(readFileSync(process.env.GITHUB_EVENT_PATH, "utf8"));
  let commits = [];
  if (candidate(pr)) {
    const endpoint = new URL(
      `/repos/${process.env.GITHUB_REPOSITORY}/pulls/${pr.number}/commits?per_page=${MAX_COMMITS}`,
      process.env.GITHUB_API_URL,
    );
    try {
      const response = await fetch(endpoint, {
        headers: {
          Authorization: `Bearer ${process.env.GITHUB_TOKEN}`,
          Accept: "application/vnd.github+json",
        },
        signal: AbortSignal.timeout(15_000),
      });
      if (response.ok) {
        const data = await response.json();
        if (Array.isArray(data)) commits = data;
      }
    } catch {
      // An unavailable verification service cannot grant the automation exception.
    }
  }
  const decision = decideDisclosure(pr, commits);
  if (!decision.ok) {
    console.error(`::error title=AI disclosure::${decision.message}`);
    process.exitCode = 1;
  } else {
    console.log(decision.message);
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  await main();
}
