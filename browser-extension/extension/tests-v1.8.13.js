"use strict";

const fs = require("node:fs");
const path = require("node:path");
const assert = require("node:assert/strict");

const root = __dirname;
const manifest = JSON.parse(fs.readFileSync(path.join(root, "manifest.json"), "utf8"));
const tx = fs.readFileSync(path.join(root, "play-keeper-god-transactions.js"), "utf8");
const packageScript = fs.readFileSync(path.join(root, "..", "scripts", "package-macos.sh"), "utf8");
const progressReader = tx.slice(
  tx.indexOf("function petProgressTextCandidates"),
  tx.indexOf("function currentPetRead"),
);
const openAttributes = tx.slice(
  tx.indexOf("async function openPetAttributes"),
  tx.indexOf("async function selectCarriedPet"),
);
const popupWait = tx.slice(
  tx.indexOf("async function waitForSynthesisPetOptions"),
  tx.indexOf("function hasForcedPetOptionIndex"),
);
const outcomeRoots = tx.slice(
  tx.indexOf("function synthesisOutcomeRoots"),
  tx.indexOf("function readSynthesisOutcome"),
);
const outcomeReader = tx.slice(
  tx.indexOf("function readSynthesisOutcome"),
  tx.indexOf("async function clickAndObserveSynthesis"),
);
const outcomeObserver = tx.slice(
  tx.indexOf("async function clickAndObserveSynthesis"),
  tx.indexOf("function aliasesFor"),
);
const inventoryReuse = tx.slice(
  tx.indexOf("function reusableInitialSynthesisInventory"),
  tx.indexOf("function rectSample"),
);

assert.equal(manifest.version, "1.8.13");
assert.match(tx, /function petAttributeFieldsReady/);
assert.match(tx, /petAttributeFieldsReady\(allowGlobalFallback = false\)/);
assert.match(progressReader, /visiblePetAttributePanels\(\)/);
assert.match(progressReader, /core\.parsePetProgressText\(candidate\.text\)/);
assert.ok(
  progressReader.indexOf("return candidates") < progressReader.indexOf('collect(document, "global fallback"'),
  "scoped attribute parsing must return before the global compatibility scan",
);
assert.match(openAttributes, /automation\/attribute-page-reused/);
assert.match(openAttributes, /waitForStableCurrentPet\(expectedPet, 1500\)/);
assert.match(openAttributes, /petAttributeFieldsReady\(\)/);
assert.match(openAttributes, /petAttributeFieldsReady\(true\)/);
assert.doesNotMatch(popupWait, /candidate\.querySelectorAll\("\*"\)/);
assert.match(popupWait, /observer\.observe\(observedPopup/);
assert.match(outcomeRoots, /SYNTHESIS_OUTCOME_ROOT_SELECTORS\.join\(","\)/);
assert.doesNotMatch(outcomeReader, /document\.querySelectorAll\("uni-view,uni-text,span,p,div"\)/);
assert.match(outcomeObserver, /25000, 750/);
assert.match(tx, /function synthesisOutcomePriority/);
assert.match(tx, /result\.kind === "success" \|\| result\.kind === "failure"\) return 3/);
assert.match(tx, /attributePageReuses: 0/);
assert.match(tx, /复用已稳定属性页/);
assert.match(tx, /inventoryPreflightReuses: 0/);
assert.match(tx, /inventorySnapshot: null/);
assert.match(inventoryReuse, /snapshot\?\.reason === "automation\/preflight"/);
assert.match(inventoryReuse, /!snapshot\?\.reusedForSynthesisAt/);
assert.match(inventoryReuse, /synthesisAttempts\) === 0/);
assert.match(inventoryReuse, /ageMs <= 10 \* 60 \* 1000/);
assert.match(tx, /refreshInventory: attempt === 1 && !initialInventory\.reusable/);
assert.match(tx, /DIAGNOSTIC_PERSIST_FALLBACKS = \[1600, 1200, 800, 400\]/);
assert.match(packageScript, /PACKAGE_FILES=\(/);

console.log("v1.8.13 scoped pet reads and attribute-page reuse checks passed");
