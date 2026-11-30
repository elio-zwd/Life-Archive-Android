"""从随包 Skill 原文重建本地模型索引，沿用资料 ID 和 Unicode 原文位置。"""

import argparse
from hashlib import sha256
import json
from pathlib import Path
import tempfile

import numpy as np
import onnxruntime as ort
from tokenizers import Tokenizer


MODEL_ID = "Xenova/bge-small-zh-v1.5@75c43b069aac4d136ba6bc1122f995fedcfd2781"
MODEL_HASH = "b9837c19ce154ff0726d398ee77abbc03a7faf0476c6f93016c84e531be7ebb5"
TOKENIZER_HASH = "48cea5d44424912a6fd1ea647bf4fe50b55ab8b1e5879c3275f80e339e8fae26"
DIMENSION = 512
MAX_TOKENS = 512


def digest(path):
    return sha256(path.read_bytes()).hexdigest()


def make_windows(tokenizer, document, chunk, body):
    start = chunk["startCharacter"]
    end = chunk["endCharacter"]
    excerpt = body[start:end]
    prefix = document["title"] + "\n" + chunk["headingPath"] + "\n"
    prefix_tokens = len(tokenizer.encode(prefix, add_special_tokens=False).ids)
    available = MAX_TOKENS - prefix_tokens - 2
    if available < 64:
        prefix = document["title"][:96] + "\n"
        available = MAX_TOKENS - len(tokenizer.encode(prefix, add_special_tokens=False).ids) - 2
    offsets = tokenizer.encode(excerpt, add_special_tokens=False).offsets
    if len(offsets) <= available:
        yield chunk, prefix + excerpt
        return
    for window, first in enumerate(range(0, len(offsets), available - 48)):
        last = min(first + available, len(offsets))
        left = 0 if first == 0 else offsets[first][0]
        right = len(excerpt) if last == len(offsets) else offsets[last - 1][1]
        yield {
            **chunk, "chunkId": f'{chunk["chunkId"]}-{window}',
            "startCharacter": start + left, "endCharacter": start + right,
        }, prefix + excerpt[left:right]
        if last == len(offsets):
            break


def encode_batch(tokenizer, session, batch):
    sequences = [encoded.ids for encoded in tokenizer.encode_batch([text for _, text in batch])]
    if max(map(len, sequences)) > MAX_TOKENS:
        raise ValueError("资料索引窗口超过模型输入长度")
    ids = np.zeros((len(batch), max(map(len, sequences))), dtype=np.int64)
    mask = np.zeros_like(ids)
    for index, sequence in enumerate(sequences):
        ids[index, :len(sequence)] = sequence
        mask[index, :len(sequence)] = 1
    tensors = {"input_ids": ids, "attention_mask": mask, "token_type_ids": np.zeros_like(ids)}
    outputs = session.run(["last_hidden_state"], tensors)[0][:, 0, :]
    norms = np.linalg.norm(outputs, axis=1, keepdims=True)
    if not np.all(np.isfinite(norms)) or np.any(norms <= 0):
        raise ValueError("资料向量无效")
    return (outputs / norms).astype("<f4")


def build(assets, destination):
    source_manifest = assets / "skill_knowledge/manifest.json"
    model = assets / "skill_knowledge_local/encoder.onnx"
    tokenizer_file = assets / "skill_knowledge_local/tokenizer.json"
    if digest(model) != MODEL_HASH or digest(tokenizer_file) != TOKENIZER_HASH:
        raise ValueError("本地检索模型或 tokenizer 与固定版本不一致")
    manifest = json.loads(source_manifest.read_text(encoding="utf-8"))
    tokenizer = Tokenizer.from_file(str(tokenizer_file))
    options = ort.SessionOptions()
    options.intra_op_num_threads = 4
    session = ort.InferenceSession(str(model), sess_options=options, providers=["CPUExecutionProvider"])
    destination.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=destination) as staging:
        staging = Path(staging)
        index_file = staging / "index-v1.bin"
        count = 0
        with index_file.open("wb") as stream:
            for skill in manifest["skills"]:
                for document in skill["documents"]:
                    original_chunks = document["chunks"]
                    document["chunks"] = []
                    if not document["retrievalEligible"] or document["type"] != "KNOWLEDGE":
                        continue
                    body = (assets / document["assetPath"]).read_text(encoding="utf-8")
                    if sha256(body.encode()).hexdigest() != document["contentHash"]:
                        raise ValueError(f'资料正文与源索引不一致：{document["assetPath"]}')
                    windows = [window for chunk in original_chunks for window in make_windows(tokenizer, document, chunk, body)]
                    for start in range(0, len(windows), 8):
                        batch = windows[start:start + 8]
                        for (chunk, text), vector in zip(batch, encode_batch(tokenizer, session, batch), strict=True):
                            chunk.update(
                                vectorOffsetBytes=stream.tell(),
                                vectorLength=DIMENSION,
                                embeddingTextHash=sha256(text.encode()).hexdigest(),
                            )
                            stream.write(vector.tobytes())
                            document["chunks"].append(chunk)
                            count += 1
                print(f'{skill["skillId"]}: {count} 个累计向量', flush=True)
        manifest.update(
            model=MODEL_ID, vectorDimension=DIMENSION, vectorEncoding="float32-le",
            sourceManifestSha256=sha256(source_manifest.read_text(encoding="utf-8").encode()).hexdigest(),
            modelSha256=MODEL_HASH,
            tokenizerSha256=TOKENIZER_HASH, vectorSha256=digest(index_file),
        )
        manifest_file = staging / "manifest.json"
        manifest_file.write_text(json.dumps(manifest, ensure_ascii=False, separators=(",", ":")) + "\n", encoding="utf-8")
        index_file.replace(destination / index_file.name)
        manifest_file.replace(destination / manifest_file.name)
    print(f"已生成 {count} 个向量")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("assets", type=Path)
    parser.add_argument("output", type=Path)
    arguments = parser.parse_args()
    build(arguments.assets, arguments.output)
