import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";

// Nothing in the lockfile may fall below these. wrangler pins older copies, so
// package.json overrides them, and a regenerated lockfile could lose that.
const FLOORS = {
  // GHSA-fgj4-8x8v-fqhm and GHSA-5p8q-mfqp-v63m
  undici: "8.14.1",
  // GHSA-8862-65x6-997w and GHSA-25qv-j4h4-x525
  ws: "8.23.4",
};

const read = (name) => JSON.parse(readFileSync(new URL(name, import.meta.url), "utf8"));

function isAtLeast(version, floor) {
  const parts = version.split("-")[0].split(".").map(Number);
  const wanted = floor.split(".").map(Number);
  for (let index = 0; index < wanted.length; index++) {
    if (parts[index] !== wanted[index]) return parts[index] > wanted[index];
  }
  return true;
}

test("the lockfile holds no undici or ws below its advisory floor", () => {
  const { packages } = read("./package-lock.json");
  for (const [name, floor] of Object.entries(FLOORS)) {
    const copies = Object.entries(packages).filter(([path]) => path.endsWith(`node_modules/${name}`));
    assert.notEqual(copies.length, 0, `${name} isn't in the lockfile. Drop its floor here and its override`);
    for (const [path, { version }] of copies) {
      assert.ok(isAtLeast(version, floor), `${path} is ${version}, below ${floor}`);
    }
  }
});

test("the lockfile was made from this package.json", () => {
  const { devDependencies, engines } = read("./package.json");
  const root = read("./package-lock.json").packages[""];
  assert.deepEqual({ devDependencies: root.devDependencies, engines: root.engines }, { devDependencies, engines });
});
