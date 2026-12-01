"use strict";

const fs = require("node:fs");
const path = require("node:path");
const assert = require("node:assert/strict");

const root = __dirname;
const manifest = JSON.parse(fs.readFileSync(path.join(root, "manifest.json"), "utf8"));
const tx = fs.readFileSync(path.join(root, "play-keeper-god-transactions.js"), "utf8");
const packageScript = fs.readFileSync(path.join(root, "..", "scripts", "package-macos.sh"), "utf8");
const popupWait = tx.slice(
  tx.indexOf("async function waitForSynthesisPetOptions"),
  tx.indexOf("function hasForcedPetOptionIndex"),
);
const outcomeReader = tx.slice(
  tx.indexOf("function readSynthesisOutcome"),
  tx.indexOf("async function clickAndObserveSynthesis"),
);

assert.equal(manifest.version, "1.8.12");
assert.match(tx, /function synthesisOutcomePriority/);
assert.match(tx, /function preferSynthesisOutcome/);
assert.match(tx, /result\.kind === "success" \|\| result\.kind === "failure"\) return 3/);
assert.doesNotMatch(tx, /请勿\|请选择/);
assert.match(tx, /const SYNTHESIS_OUTCOME_ROOT_SELECTORS/);
assert.match(tx, /function synthesisOutcomeRoots/);
assert.doesNotMatch(outcomeReader, /document\.querySelectorAll\("uni-view,uni-text,span,p,div"\)/);
assert.doesNotMatch(popupWait, /candidate\.querySelectorAll\("\*"\)/);
assert.match(popupWait, /observer\.observe\(observedPopup/);
assert.match(tx, /DIAGNOSTIC_MAX_EVENTS = 2000/);
assert.match(tx, /DIAGNOSTIC_PERSISTED_EVENTS = 1600/);
assert.match(tx, /DIAGNOSTIC_PERSIST_FALLBACKS = \[1600, 1200, 800, 400\]/);
assert.match(tx, /repeatCount/);
assert.match(packageScript, /PACKAGE_FILES=\(/);
assert.match(packageScript, /README-v\$\{VERSION\}\.md/);
assert.doesNotMatch(packageScript, /zip -qr "\$OUTPUT_FILE" \./);

console.log("v1.8.12 scoped observers, diagnostics and slim packaging checks passed");
