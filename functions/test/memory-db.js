import assert from 'node:assert/strict';

export class MemoryDb {
  values = new Map();
  serial = 0;

  collection(name) {
    const prefix = name + '/';
    const db = this;
    const query = (filters = []) => ({
      where: (field, comparator, value) => query([...filters, [field, comparator, value]]),
      orderBy: () => query(filters),
      limit: () => query(filters),
      get: async () => ({
        docs: [...db.values.entries()].filter(([key, doc]) => key.startsWith(prefix) && filters.every(
          ([field, comparator, value]) => comparator === 'in' ? value.includes(doc[field]) :
            comparator === '==' ? doc[field] === value : doc[field] > value
        )).map(([key]) => db.collection(name).doc(key.slice(prefix.length)).getSync())
      })
    });
    return {
      ...query(),
      doc(id = 'id_' + ++db.serial) {
        const key = prefix + id;
        const ref = {
          id, key,
          collection: child => db.collection(key + '/' + child),
          getSync() {
            const record = db.values.get(key);
            return { ref, id, exists: Boolean(record), data: () => record, get: field => record?.[field] };
          },
          get: async () => ref.getSync(),
          delete: async () => db.values.delete(key),
          set: async data => db.values.set(key, { ...data }),
          update: async data => db.values.set(key, { ...db.values.get(key), ...data })
        };
        return ref;
      }
    };
  }

  async runTransaction(body) {
    const writes = [];
    const write = (ref, value, merge) => writes.push(() =>
      this.values.set(ref.key, { ...(merge && this.values.get(ref.key)), ...value }));
    const result = await body({
      get: async target => {
        assert.equal(writes.length, 0, 'Firestore reads must precede writes');
        return target.get();
      },
      set: (ref, data, options) => write(ref, data, options?.merge),
      update: (ref, data) => write(ref, data, true),
      delete: ref => writes.push(() => this.values.delete(ref.key)),
      create: (ref, data) => write(ref, data, false)
    });
    writes.forEach(commit => commit());
    return result;
  }
}
