import sqlite3
from pathlib import Path

class MemoryStore:
    def __init__(self,path:Path):
        path.parent.mkdir(parents=True,exist_ok=True); self.db=sqlite3.connect(path)
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.execute("CREATE TABLE IF NOT EXISTS memory_items(id INTEGER PRIMARY KEY,category TEXT NOT NULL,content TEXT NOT NULL,created_at TEXT DEFAULT CURRENT_TIMESTAMP)")
        self.db.execute("CREATE VIRTUAL TABLE IF NOT EXISTS memory_fts USING fts5(content,category UNINDEXED,item_id UNINDEXED)")
        self.db.commit()
    def remember(self,content,category="general"):
        content=content.strip()
        if not content or len(content)>12000: raise ValueError("Memory must contain 1..12000 characters")
        cur=self.db.execute("INSERT INTO memory_items(category,content) VALUES(?,?)",(category,content))
        item_id=int(cur.lastrowid)
        self.db.execute("INSERT INTO memory_fts(content,category,item_id) VALUES(?,?,?)",(content,category,str(item_id)))
        self.db.commit(); return {"id":item_id,"category":category,"stored":True}
    def search(self,query,limit=8):
        terms=" ".join(x for x in query.replace('"'," ").split() if x)
        if not terms: return []
        rows=self.db.execute("""SELECT m.id,m.category,m.content,m.created_at FROM memory_fts f
          JOIN memory_items m ON m.id=CAST(f.item_id AS INTEGER) WHERE memory_fts MATCH ?
          ORDER BY rank LIMIT ?""",(terms,max(1,min(limit,20)))).fetchall()
        return [dict(id=r[0],category=r[1],content=r[2],created_at=r[3]) for r in rows]
    def delete(self,item_id):
        self.db.execute("DELETE FROM memory_fts WHERE item_id=?",(str(item_id),))
        cur=self.db.execute("DELETE FROM memory_items WHERE id=?",(item_id,)); self.db.commit()
        return cur.rowcount>0
    def close(self): self.db.close()
