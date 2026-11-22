import os
from queue import Queue
from threading import Thread

from sqlalchemy import create_engine, event, text, Column, Integer, String, Float, DateTime, Text, func
from sqlalchemy.orm import declarative_base, sessionmaker

from pathlib import Path
from dotenv import load_dotenv

load_dotenv(Path(__file__).parent / ".env")

DATABASE_URL = os.getenv("DATABASE_URL", f"sqlite:///{Path(__file__).parent / 'reels.db'}")
# Anchor relative SQLite paths (e.g. sqlite:///reels.db) to the project directory
# so the location doesn't depend on where the script is run from.
if DATABASE_URL.startswith("sqlite:///"):
    db_file = DATABASE_URL[len("sqlite:///"):]
    if db_file and not db_file.startswith("/"):
        DATABASE_URL = f"sqlite:///{Path(__file__).parent / db_file}"
engine = create_engine(
    DATABASE_URL,
    connect_args={"check_same_thread": False, "timeout": 30},  # 30s busy timeout
)

# WAL mode: readers don't block the writer and vice versa, so a second
# process (e.g. scheduler + manual run) won't trip over "database is locked".
@event.listens_for(engine, "connect")
def _set_sqlite_pragma(dbapi_connection, _connection_record):
    cursor = dbapi_connection.cursor()
    cursor.execute("PRAGMA journal_mode=WAL")
    cursor.close()

Base = declarative_base()


class InstagramReels(Base):
    """Original table — kept for backwards compat with existing 10 rows."""
    __tablename__ = "instagram_reels"
    id = Column(Integer, primary_key=True)
    uuid = Column(String(64))
    title = Column(String(512))
    user_id = Column(String(64))
    url = Column(String(2048))
    category = Column(String(128))


class User(Base):
    __tablename__ = "users"
    id = Column(Integer, primary_key=True)
    ig_user_id = Column(String(64), unique=True)
    username = Column(String(128))
    first_seen = Column(DateTime, server_default=func.now())


class Reel(Base):
    __tablename__ = "reels"
    id = Column(Integer, primary_key=True)
    ig_media_id = Column(String(64), unique=True)
    user_id = Column(Integer)
    tag = Column(String(128))
    url = Column(String(2048))
    file_path = Column(String(1024))
    downloaded_at = Column(DateTime, server_default=func.now())
    title = Column(String(512))
    description = Column(Text)
    uploader = Column(String(256))
    uploader_id = Column(String(64))
    duration = Column(Float)
    view_count = Column(Integer)
    like_count = Column(Integer)
    comment_count = Column(Integer)
    music_track = Column(String(512))
    music_artist = Column(String(256))
    thumbnail_url = Column(String(2048))
    hashtags = Column(Text)
    upload_date = Column(String(16))
    raw_metadata = Column(Text)


class Classification(Base):
    __tablename__ = "classifications"
    id = Column(Integer, primary_key=True)
    reel_id = Column(Integer, index=True)  # indexed: queried by every classify run
    clip_label = Column(String(128))
    confidence = Column(Float)
    classified_at = Column(DateTime, server_default=func.now())


Base.metadata.create_all(engine)
Session = sessionmaker(bind=engine)


class DBWriter:
    """Single background thread that serializes all DB writes."""
    def __init__(self):
        self.queue = Queue()
        self.worker = Thread(target=self._run, daemon=True)
        self.worker.start()

    def add(self, obj):
        self.queue.put(obj)

    def _run(self):
        session = Session()
        try:
            while True:
                obj = self.queue.get()
                try:
                    session.add(obj)
                    session.commit()
                except Exception as e:
                    print(f"DB write failed: {e}")
                    session.rollback()
                finally:
                    self.queue.task_done()
        finally:
            session.close()

    def join(self):
        self.queue.join()
