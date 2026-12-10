// Firestore セキュリティルールのテスト（Firestore エミュレータ上で実行: npm run test:rules）
import { after, before, beforeEach, describe, test } from 'node:test';
import { readFileSync } from 'node:fs';
import {
  assertFails, assertSucceeds, initializeTestEnvironment,
} from '@firebase/rules-unit-testing';
import {
  arrayUnion, deleteDoc, doc, getDoc, getDocs, collection, serverTimestamp, setDoc, updateDoc, Timestamp,
} from 'firebase/firestore';

let env;

const CHANNELS = {
  ids: ['news', 'incident', 'campaign'],
  items: [
    { id: 'news', name: 'お知らせ' },
    { id: 'incident', name: '障害情報' },
    { id: 'campaign', name: 'キャンペーン' },
  ],
};

const valid = (extra = {}) => ({
  token: 'fake-token-aaaaaaaaaaaa',
  channels: ['news'],
  userAgent: 'test',
  createdAt: serverTimestamp(),
  updatedAt: serverTimestamp(),
  ...extra,
});

before(async () => {
  env = await initializeTestEnvironment({
    projectId: 'demo-fcm-test',
    firestore: { rules: readFileSync('../firebase/firestore.rules', 'utf8') },
  });
});

after(async () => env.cleanup());

beforeEach(async () => {
  await env.clearFirestore();
  await env.withSecurityRulesDisabled(async (ctx) => {
    await setDoc(doc(ctx.firestore(), 'config/channels'), CHANNELS);
  });
});

const alice = () => env.authenticatedContext('alice').firestore();
const bob = () => env.authenticatedContext('bob').firestore();
const anon = () => env.unauthenticatedContext().firestore();

describe('config/channels', () => {
  test('未認証でも読める', () => assertSucceeds(getDoc(doc(anon(), 'config/channels'))));
  test('利用者は書けない', () => assertFails(setDoc(doc(alice(), 'config/channels'), { ids: ['x'], items: [] })));
});

describe('subscribers/{uid}', () => {
  test('本人は有効なデータで作成できる', () => assertSucceeds(setDoc(doc(alice(), 'subscribers/alice'), valid())));
  test('本人は読める', async () => {
    await setDoc(doc(alice(), 'subscribers/alice'), valid());
    await assertSucceeds(getDoc(doc(alice(), 'subscribers/alice')));
  });
  test('未認証は作成できない', () => assertFails(setDoc(doc(anon(), 'subscribers/alice'), valid())));
  test('他人のドキュメントは作成できない', () => assertFails(setDoc(doc(bob(), 'subscribers/alice'), valid())));
  test('他人のドキュメントは読めない', async () => {
    await setDoc(doc(alice(), 'subscribers/alice'), valid());
    await assertFails(getDoc(doc(bob(), 'subscribers/alice')));
  });
  test('一覧取得はできない（他人のトークン収集防止）', () => assertFails(getDocs(collection(alice(), 'subscribers'))));
  test('存在しないチャネルは登録できない', () => assertFails(setDoc(doc(alice(), 'subscribers/alice'), valid({ channels: ['unknown'] }))));
  test('チャネル重複は不可', () => assertFails(setDoc(doc(alice(), 'subscribers/alice'), valid({ channels: ['news', 'news'] }))));
  test('未定義フィールドは追加できない', () => assertFails(setDoc(doc(alice(), 'subscribers/alice'), valid({ invalid: false }))));
  test('トークン空は不可', () => assertFails(setDoc(doc(alice(), 'subscribers/alice'), valid({ token: '' }))));
  test('トークン 4097 文字は不可', () => assertFails(setDoc(doc(alice(), 'subscribers/alice'), valid({ token: 'x'.repeat(4097) }))));
  test('createdAt を任意の値にできない', () => assertFails(setDoc(doc(alice(), 'subscribers/alice'),
    valid({ createdAt: Timestamp.fromDate(new Date('2000-01-01')) }))));
  test('arrayUnion でチャネル追加できる', async () => {
    await setDoc(doc(alice(), 'subscribers/alice'), valid());
    await assertSucceeds(updateDoc(doc(alice(), 'subscribers/alice'),
      { channels: arrayUnion('incident'), updatedAt: serverTimestamp() }));
  });
  test('updatedAt を更新しない更新は不可', async () => {
    await setDoc(doc(alice(), 'subscribers/alice'), valid());
    await assertFails(updateDoc(doc(alice(), 'subscribers/alice'), { channels: ['news', 'incident'] }));
  });
  test('更新で createdAt は変えられない', async () => {
    await setDoc(doc(alice(), 'subscribers/alice'), valid());
    await assertFails(updateDoc(doc(alice(), 'subscribers/alice'),
      { createdAt: serverTimestamp(), updatedAt: serverTimestamp() }));
  });
  test('本人は削除できる / 他人は削除できない', async () => {
    await setDoc(doc(alice(), 'subscribers/alice'), valid());
    await assertFails(deleteDoc(doc(bob(), 'subscribers/alice')));
    await assertSucceeds(deleteDoc(doc(alice(), 'subscribers/alice')));
  });
});

describe('その他のコレクション', () => {
  test('送信履歴などは読めない', () => assertFails(getDoc(doc(alice(), 'sendJobs/x'))));
  test('書けない', () => assertFails(setDoc(doc(alice(), 'sendJobs/x'), { a: 1 })));
});
