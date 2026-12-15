// セキュリティルール: 受信ページに必要なことだけができる
import { check, finish, db, commit, fields, ID } from './lib.mjs';

const ok = async (name, p) => { const r = await p; check(`許可: ${name}`, r.status === 200, r); };
const ng = async (name, p) => { const r = await p; check(`拒否: ${name}`, r.status === 403, r); };

const T = fields('tok-r', ['news']);
await ok('登録', commit(ID('r1'), T));
await ok('変更', commit(ID('r1'), fields('tok-r', ['news', 'sale'])));
await ok('停止（トピックなし）', commit(ID('r1'), fields('tok-r', [])));
await ok('トピック 100 個', commit(ID('r1'), fields('tok-r', Array.from({ length: 100 }, (_, i) => `t${i}`))));
await ok('番号を指定した読み取り', db(`/registrations/${ID('r1')}`));
await ng('一覧の読み取り', db('/registrations'));
await ng('検索', db(':runQuery', { method: 'POST', body: { structuredQuery: { from: [{ collectionId: 'registrations' }] } } }));
await ng('削除', db(`/registrations/${ID('r1')}`, { method: 'DELETE' }));
await ng('短い番号', commit('short', T));
await ng('余分な項目', commit(ID('r2'), { ...T, name: { stringValue: 'x' } }));
await ng('宛先なし', commit(ID('r2'), { topics: T.topics }));
await ng('空の宛先', commit(ID('r2'), fields('', ['news'])));
await ng('長すぎる宛先', commit(ID('r2'), fields('x'.repeat(4097), ['news'])));
await ng('トピック 101 個', commit(ID('r2'), fields('tok-r', Array.from({ length: 101 }, (_, i) => `t${i}`))));
await ng('使えない文字のトピック', commit(ID('r2'), fields('tok-r', ['あ'])));
await ng('カンマ入りのトピック', commit(ID('r2'), fields('tok-r', ['a,,b'])));
await ng('時刻なし', commit(ID('r2'), T, { transform: false }));
await ng('時刻の偽装', commit(ID('r2'), { ...T, updatedAt: { timestampValue: '2020-01-01T00:00:00Z' } }, { transform: false }));
await ng('ほかの場所への書き込み', commit(ID('r2'), T, { coll: 'other' }));
await db(`/registrations/${ID('r1')}`, { method: 'DELETE', owner: true });
finish();
