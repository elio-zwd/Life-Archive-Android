import { cp, mkdir, readFile, writeFile, rm } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const root = path.dirname(fileURLToPath(import.meta.url));
const target = path.resolve(root, '../core/markdown/build/generated/readerAssets/reader');
// 只清理由本脚本生成的目录，避免旧版本残留在增量 APK 中。
await rm(target, { recursive: true, force: true });
const assets = {
  // 保留 TeX 的动态扩展、辅助功能、语音数据及 SVG 动态字形。
  mathjax: ['mathjax', 'tex-svg.js', 'input', 'output', 'a11y', 'sre', 'ui', 'core.js', 'loader.js', 'startup.js'],
  'fonts/mathjax-newcm-font': ['@mathjax/mathjax-newcm-font', 'svg.js', 'svg'],
  mermaid: ['mermaid/dist', 'mermaid.esm.min.mjs', 'chunks/mermaid.esm.min'],
  pdfjs: ['pdfjs-dist', 'legacy/build/pdf.mjs', 'legacy/build/pdf.worker.mjs', 'cmaps', 'standard_fonts', 'wasm', 'iccs'],
  purify: ['dompurify/dist', 'purify.min.js'],
};
for (const [folder, [dependency, ...entries]] of Object.entries(assets)) {
  for (const entry of entries) {
    await cp(path.join(root, 'node_modules', dependency, entry), path.join(target, folder, entry), {
      recursive: true, filter: file => !file.endsWith('.map'),
    });
  }
}
const manifest = JSON.parse(await readFile(path.join(root, 'package.json'), 'utf8'));
await writeFile(path.join(target, 'versions.json'), JSON.stringify(manifest.dependencies, null, 2));
await mkdir(path.join(target, 'licenses'), { recursive: true });
for (const [name, from] of [['mathjax', 'mathjax/LICENSE'], ['mermaid', 'mermaid/LICENSE'], ['pdfjs', 'pdfjs-dist/LICENSE'], ['dompurify', 'dompurify/LICENSE'], ['mathjax-font', 'mathjax/LICENSE']]) {
  await cp(path.join(root, 'node_modules', from), path.join(target, 'licenses', `${name}.txt`));
}
await cp(path.join(root, 'node_modules/@mathjax/mathjax-newcm-font/package.json'), path.join(target, 'licenses/mathjax-font-package.json'));
