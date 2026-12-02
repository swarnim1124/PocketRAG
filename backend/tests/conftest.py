import os
from tempfile import TemporaryDirectory


storage = TemporaryDirectory(prefix="pocketrag-tests-")
os.environ["STORAGE_DIR"] = storage.name
