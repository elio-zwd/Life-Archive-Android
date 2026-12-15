"""仅从指定的 Google Drive 压缩包恢复项目锁定的 SDK 输入。"""
import hashlib
import os
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]


def restore(target: Path, file_id: str):
    if not re.fullmatch(r"[a-zA-Z0-9_-]+", file_id):
        raise SystemExit("缺少有效的 CUBISM_DRIVE_ID，请在云环境变量中设置文件 ID。")
    url = f"https://drive.usercontent.google.com/download?id={file_id}&export=download&confirm=t"
    with tempfile.TemporaryDirectory(dir=target.parent) as work:
        archive = Path(work) / "sdk.zip"
        stage = Path(work) / "CubismSdkForJava"
        subprocess.run([
            "curl", "-fsSL", "--proto", "=https", "--retry", "2",
            "--max-time", "180", "--max-filesize", "104857600",
            "-o", str(archive), url,
        ], check=True)
        if not zipfile.is_zipfile(archive):
            raise SystemExit("未下载到 ZIP，请检查 Google Drive 文件权限。")
        # 仅写入锁定路径，不执行包内脚本，全部匹配后才启用。
        with zipfile.ZipFile(archive) as sdk:
            lines = (ROOT / "gradle/cubism-sdk.sha256").read_text("utf-8").splitlines()
            for line in lines:
                if not line or line.startswith("#"):
                    continue
                digest, name = line.split("  ", 1)
                output = stage / name
                if not output.resolve().is_relative_to(stage):
                    raise ValueError("SDK 清单路径越界")
                entry = sdk.getinfo(f"CubismSdkForJava/{name}")
                if entry.file_size > 100 * 1024 * 1024:
                    raise ValueError(name)
                data = sdk.read(entry)
                if hashlib.sha256(data).hexdigest() != digest:
                    raise ValueError(f"SDK 文件哈希不符：{name}")
                output.parent.mkdir(parents=True, exist_ok=True)
                output.write_bytes(data)
            info = sdk.getinfo("CubismSdkForJava/cubism-info.yml")
            if info.file_size > 65536:
                raise ValueError(info.filename)
            metadata = sdk.read(info)
            if not re.search(rb"(?m)^\s*version:\s*5-r\.5\s*$", metadata):
                raise ValueError("需要 Cubism SDK for Java 5 R5")
            (stage / "cubism-info.yml").write_bytes(metadata)
        stage.rename(target)


if __name__ == "__main__":
    restore(Path(os.environ["CUBISM_SDK_DIR"]), os.getenv("CUBISM_DRIVE_ID", ""))
