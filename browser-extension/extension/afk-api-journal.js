"use strict";

// 扩展自身的IndexedDB只保存最后一笔脱敏事务，不保存游戏令牌。
globalThis.PlayKeeperApiJournal = (() => {
  let database;
  function open() {
    database ||= new Promise((resolve, reject) => {
      const request = indexedDB.open("playkeeper-api-transactions", 1);
      request.onupgradeneeded = () => request.result.createObjectStore("accounts");
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(new Error("无法打开事务检查点，停止操作"));
    });
    return database;
  }
  return {
    async get(uid) {
      const db = await open();
      return new Promise((resolve, reject) => {
        const transaction = db.transaction("accounts", "readonly");
        const request = transaction.objectStore("accounts").get(uid);
        request.onsuccess = () => resolve(request.result || null);
        request.onerror = () => reject(new Error("读取事务检查点失败"));
      });
    },
    async put(uid, record) {
      const db = await open();
      return new Promise((resolve, reject) => {
        const transaction = db.transaction("accounts", "readwrite");
        transaction.objectStore("accounts").put(record, uid);
        transaction.oncomplete = () => resolve();
        transaction.onerror = transaction.onabort = () => reject(new Error("保存事务检查点失败，停止操作"));
      });
    },
  };
})();
