// public/ をコピーし、src/ を 1 ファイルずつにバンドルして dist/ に出力する（実行時に CDN を使わない）。
import { build } from 'esbuild';
import { cpSync, existsSync, mkdirSync, rmSync, copyFileSync } from 'node:fs';

rmSync('dist', { recursive: true, force: true });
mkdirSync('dist', { recursive: true });
cpSync('public', 'dist', { recursive: true });

// firebase-config.js が無ければ example をコピー（値は配備時に差し替える）
if (!existsSync('dist/firebase-config.js')) {
  copyFileSync('public/firebase-config.example.js', 'dist/firebase-config.js');
}

const common = { bundle: true, minify: true, sourcemap: true, target: ['es2022'], legalComments: 'none' };
await build({ ...common, entryPoints: ['src/app.js'], outfile: 'dist/app.js', format: 'esm' });
// Service Worker はクラシックスクリプト（importScripts を使うため）
await build({ ...common, entryPoints: ['src/sw.js'], outfile: 'dist/firebase-messaging-sw.js', format: 'iife' });
console.log('built: dist/');
