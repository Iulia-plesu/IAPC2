// Epic 2, Story 1, Task 1: checks search_knowledge with the official MCP Inspector (CLI mode).
//
//   npm install          once
//   npm run check        the whole stack must be running (docker compose up)
//   npm run check -- http://localhost:8083/mcp      another server address
//
// Exit code 0 = every check passed, 1 = at least one failed.
import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import path from "node:path";

const url = process.argv[2] ?? "http://localhost:8080/mcp-kb-server/mcp";
const inspector = path.join(path.dirname(fileURLToPath(import.meta.url)),
  "node_modules/@modelcontextprotocol/inspector/clients/launcher/build/index.js");

function inspect(...args) {
  const run = spawnSync(process.execPath,
    [inspector, "--cli", "--server-url", url, "--transport", "http", "--format", "json", ...args],
    { encoding: "utf8", timeout: 60_000 });
  let result;
  try {
    result = JSON.parse(run.stdout).result;
  } catch {
    // no JSON on stdout: the exit code and stderr tell why
  }
  return { exit: run.status, result, stderr: (run.stderr ?? "").trim() };
}

const call = (args) => inspect("--method", "tools/call", "--tool-name", "search_knowledge",
  "--tool-args-json", JSON.stringify(args));

let failed = 0;
function check(name, run, problemOf, detail = () => "") {
  let problem;
  try {
    problem = problemOf(run);
  } catch (e) {
    problem = e.message;
  }
  if (problem) {
    failed++;
    console.log(`FAIL  ${name}\n      ${problem}${run.stderr ? `\n      ${run.stderr}` : ""}`);
  } else {
    console.log(`PASS  ${name}${detail(run)}`);
  }
}

const CITATION = ["label", "doc_id", "source", "version", "page", "section", "chunk_index", "chunk_id", "checksum"];

/** Problem with a successful search, or undefined. */
function searchProblem({ exit, result }, topK, source) {
  if (exit !== 0) return `exit code ${exit}, expected 0`;
  const { count, results } = result.structuredContent;
  if (count < 1) return "no chunks returned: are the sample PDFs ingested?";
  if (count > topK || count !== results.length) return `count ${count}, ${results.length} results, top_k ${topK}`;
  for (const { text, citation } of results) {
    const missing = CITATION.filter((key) => citation[key] === undefined);
    if (!text || missing.length) return `a chunk has no text or lacks citation fields: ${missing}`;
    if (source && citation.source !== source) return `filter ignored: got ${citation.source}`;
  }
}

const found = ({ result }) => result.structuredContent.results
  .map((r) => `\n        ${r.rank}. ${r.score.toFixed(3)}  ${r.citation.label}  (${r.citation.section})`).join("");

/** Problem with an INVALID_ARGUMENT answer, or undefined. Inspector exits 5 when isError is true. */
function invalidProblem({ exit, result }, ...fields) {
  if (exit !== 5) return `exit code ${exit}, expected 5 (tool error)`;
  const { code, details } = result.structuredContent.error;
  const got = details.map((d) => d.field).join();
  if (code !== "INVALID_ARGUMENT" || got !== fields.join()) return `got ${code} for "${got}"`;
}

const why = ({ result }) => result.structuredContent.error.details.map((d) => `\n        ${d.field}: ${d.message}`).join("");

console.log(`MCP Inspector checks against ${url}\n`);

const hello = inspect("--method", "initialize");
check("handshake", hello, ({ exit }) => exit !== 0 && `exit code ${exit}: cannot connect`,
  ({ result }) => `  (${result.serverInfo.name} ${result.serverInfo.version}, protocol ${result.protocolVersion})`);
if (failed) {
  console.log("\nIs the stack running? Right after a start, wait a minute until the gateway answers.");
  process.exit(1);
}

check("tools/list --strict: search_knowledge has a clean schema", inspect("--method", "tools/list", "--strict"),
  ({ exit, result }) => {
    if (exit !== 0) return `exit code ${exit}, expected 0`;
    const tool = result.tools.find((t) => t.name === "search_knowledge");
    const { properties, required } = tool.inputSchema;
    if (Object.keys(properties).sort().join() !== "filter,query,top_k") return "unexpected arguments";
    if (required.join() !== "query") return "only query should be required";
    if (!tool.description || Object.values(properties).some((p) => !p.description)) return "missing description";
  }, () => "  (query, filter, top_k)");

check("search with the default top_k", call({ query: "How long must records be kept?" }),
  (run) => searchProblem(run, 5), found);
check("search with top_k 2 and a source filter",
  call({ query: "cost per GB for Team A", top_k: 2, filter: { source: "sample-tables.pdf" } }),
  (run) => searchProblem(run, 2, "sample-tables.pdf"), found);
check("a filter that matches nothing gives an empty result, not an error",
  call({ query: "records", filter: { source: "no-such-file.pdf" } }),
  ({ exit, result }) => (exit !== 0 || result.structuredContent.count !== 0) && "expected count 0");

check("missing query is a structured error", call({}), (run) => invalidProblem(run, "query"), why);
check("top_k out of range is a structured error", call({ query: "x", top_k: 50 }),
  (run) => invalidProblem(run, "top_k"), why);
check("unknown filter field is a structured error", call({ query: "x", filter: { author: "me" } }),
  (run) => invalidProblem(run, "filter.author"), why);

console.log(failed ? `\n${failed} check(s) FAILED` : "\nOK: all checks passed");
process.exit(failed ? 1 : 0);
