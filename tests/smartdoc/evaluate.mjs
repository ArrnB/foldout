// node tests/smartdoc/evaluate.mjs foldout-scanner.html <set dir> [results.json]
// Per background: found right (all corners within 3% of the diagonal), right and
// sure (>= 0.95, would auto-capture), sure but wrong, unsure and wrong, none.
import { readFileSync, writeFileSync } from "node:fs";
const [html, dir, outFile] = process.argv.slice(2);
const js = readFileSync(html, "utf8").match(/<script>([\s\S]*)<\/script>/)[1];
const st = js.indexOf("  function detectDocument("), en = js.indexOf("\n  }\n", st);
const detect = new Function(js.slice(st, en + 4) + "return detectDocument;")();
const index = JSON.parse(readFileSync(`${dir}/index.json`, "utf8"));
const SURE = 0.95, OK = 0.03;
const err = (c, q, diag) => {
  let best = Infinity;
  for (const order of [[0, 1, 2, 3], [0, 3, 2, 1]])
    for (let s = 0; s < 4; s++) {
      let worst = 0;
      for (let i = 0; i < 4; i++) { const p = c[order[(i + s) % 4]], t = q[i]; worst = Math.max(worst, Math.hypot(p.x - t[0], p.y - t[1])); }
      best = Math.min(best, worst);
    }
  return best / diag;
};
const stats = {}, out = {}, times = [];
for (const s of index) {
  const rgba = new Uint8Array(readFileSync(`${dir}/${s.name}.rgba`));
  const t0 = performance.now();
  const r = detect(rgba, s.w, s.h);
  times.push(performance.now() - t0);
  const b = stats[s.bg] ??= { n: 0, right: 0, rightSure: 0, sureWrong: 0, wrong: 0, none: 0 };
  b.n++;
  let verdict = "none";
  if (r) {
    const e = err(r.corners, s.quad, Math.hypot(s.w, s.h));
    verdict = e <= OK ? (r.score >= SURE ? "rightSure" : "right") : (r.score >= SURE ? "sureWrong" : "wrong");
    out[s.name] = { verdict, score: +r.score.toFixed(2), err: +e.toFixed(3), method: r.method, debug: r.debug, cutOff: r.cutOff, corners: r.corners.map(p => [+p.x.toFixed(1), +p.y.toFixed(1)]) };
  } else out[s.name] = { verdict };
  if (verdict === "rightSure") { b.right++; b.rightSure++; } else b[verdict]++;
}
const pct = (a, n) => (100 * a / n).toFixed(1).padStart(5) + "%";
const tot = { n: 0, right: 0, rightSure: 0, sureWrong: 0, wrong: 0, none: 0 };
console.log("background     frames   right  right+sure  SURE-WRONG  wrong   none");
for (const [bg, b] of Object.entries(stats).sort()) {
  for (const k in tot) tot[k] += b[k];
  console.log(`${bg}  ${String(b.n).padStart(6)}  ${pct(b.right, b.n)}  ${pct(b.rightSure, b.n)}      ${pct(b.sureWrong, b.n)}  ${pct(b.wrong, b.n)} ${pct(b.none, b.n)}`);
}
console.log(`all           ${String(tot.n).padStart(6)}  ${pct(tot.right, tot.n)}  ${pct(tot.rightSure, tot.n)}      ${pct(tot.sureWrong, tot.n)}  ${pct(tot.wrong, tot.n)} ${pct(tot.none, tot.n)}   (sure-wrong: ${tot.sureWrong} frames)`);
times.sort((a, b) => a - b);
console.log(`time median ${times[times.length >> 1].toFixed(0)} ms, p90 ${times[Math.floor(times.length * 0.9)].toFixed(0)} ms`);
if (outFile) writeFileSync(outFile, JSON.stringify(out));
