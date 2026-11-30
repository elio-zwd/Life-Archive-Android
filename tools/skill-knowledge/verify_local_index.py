"""核对随包本地索引的来源、向量布局与固定 18 题文件检索。"""

import argparse
from collections import Counter
from hashlib import sha256
import json
import math
from pathlib import Path
import re
from time import perf_counter

import numpy as np
import onnxruntime as ort
from tokenizers import Tokenizer

from build_local_index import DIMENSION, MODEL_HASH, MODEL_ID, TOKENIZER_HASH, digest, encode_batch

cases = {
    "richard_feynman": [
        ("直接", "费曼为什么差点拒绝诺贝尔奖？", "重大决策"),
        ("直接", "费曼如何调查挑战者号事故中的橡胶密封圈？", "重大决策"),
        ("直接", "费曼的表达有哪些语言节奏和比喻习惯？", "表达风格"),
        ("改写", "我能背出这个东西的叫法，却说不出它怎么运转，这算弄明白了吗？", "著作与系统"),
        ("改写", "考试里能背出定义，换个真实场景就答不出来。费曼举过什么例子？", "重大决策"),
        ("改写", "实验结果和我的预期一样，我怎样检查自己是不是真的找到了规律？", "著作与系统"),
    ],
    "naval_ravikant": [
        ("直接", "纳瓦尔说的无许可杠杆是什么？", "著作与系统"),
        ("直接", "纳瓦尔在长播客里被追问时是怎样思考的？", "agent2-conversations"),
        ("直接", "纳瓦尔经常用哪些对称句式？", "agent3-expression"),
        ("改写", "怎样让自己的成果反复被人使用，而不用每次都亲自做一遍？", "著作与系统"),
        ("改写", "总觉得下一件想买到的东西会让我快乐，为什么这个清单一直列不完？", "agent2-conversations"),
        ("改写", "为什么他的观点常常压缩成一句短话，后半句又立刻反转？", "agent3-expression"),
    ],
    "andrej_karpathy": [
        ("直接", "Software 2.0 是什么意思？", "01-writings"),
        ("直接", "他为什么创立 Eureka Labs？", "05-decisions"),
        ("直接", "外界对 Vibe Coding 有什么批评？", "04-external-views"),
        ("改写", "有种程序是人工逐条规定行为，还有种程序从示例学出行为，他怎么解释这两个体系？", "01-writings"),
        ("改写", "他希望借助人工智能助教，让少数老师编的课能服务更多学生，这个尝试是怎么开始的？", "05-decisions"),
        ("改写", "大家担心用自然语言叫程序自动改动，但开发者读不懂改了什么，他的说法引发了哪些争议？", "04-external-views"),
    ],
}

def features(text):
    counts = Counter()
    for token in re.findall(r"[\u3400-\u9fff]+|[a-z0-9]+", text.lower()):
        if token[0].isascii():
            counts[token] += 1
        else:
            counts.update(token[i:i + 2] for i in range(len(token) - 1))
    return counts


def keyword_scores(passages, query):
    terms = features(query)
    frequencies = Counter(word for passage in passages for word in passage)
    sizes = [sum(passage.values()) for passage in passages]
    average = sum(sizes) / len(sizes)
    return [
        sum(
            math.log1p((len(passages) - frequencies[word] + 0.5) / (frequencies[word] + 0.5)) *
            (2.2 * passage[word]) / (passage[word] + 1.2 * (0.25 + 0.75 * size / average))
            for word in terms if passage[word]
        )
        for passage, size in zip(passages, sizes)
    ]


def rank_files(scores, names):
    best = {}
    for score, name in zip(scores, names):
        best[name] = max(float(score), best.get(name, -math.inf))
    return sorted(best, key=lambda name: (-best[name], name))


def verify(assets):
    local = assets / "skill_knowledge_local"
    manifest = json.loads((local / "manifest.json").read_text(encoding="utf-8"))
    model = local / "encoder.onnx"
    tokenizer_file = local / "tokenizer.json"
    binary = local / "index-v1.bin"
    cloud_manifest = assets / "skill_knowledge/manifest.json"
    source_hash = sha256(cloud_manifest.read_text(encoding="utf-8").encode()).hexdigest()
    assert manifest["model"] == MODEL_ID and manifest["vectorDimension"] == DIMENSION
    assert manifest["modelSha256"] == digest(model) == MODEL_HASH
    assert manifest["tokenizerSha256"] == digest(tokenizer_file) == TOKENIZER_HASH
    assert manifest["sourceManifestSha256"] == source_hash and manifest["vectorSha256"] == digest(binary)
    vectors = np.fromfile(binary, dtype="<f4").reshape((-1, DIMENSION))
    count = 0
    for skill in manifest["skills"]:
        for document in skill["documents"]:
            if not document["chunks"]:
                continue
            body = (assets / document["assetPath"]).read_text(encoding="utf-8")
            assert sha256(body.encode()).hexdigest() == document["contentHash"]
            for chunk in document["chunks"]:
                assert chunk["vectorOffsetBytes"] == count * DIMENSION * 4
                assert 0 <= chunk["startCharacter"] < chunk["endCharacter"] <= len(body)
                assert chunk["vectorLength"] == DIMENSION
                count += 1
    assert count == len(vectors) and np.all(np.isfinite(vectors))

    tokenizer = Tokenizer.from_file(str(tokenizer_file))
    options = ort.SessionOptions()
    options.intra_op_num_threads = 4
    session = ort.InferenceSession(str(model), sess_options=options, providers=["CPUExecutionProvider"])
    samples, times = [], []
    for skill in manifest["skills"]:
        if skill["skillId"] not in cases:
            continue
        names, offsets, terms = [], [], []
        for document in skill["documents"]:
            if not document["chunks"]:
                continue
            path = assets / document["assetPath"]
            body = path.read_text(encoding="utf-8")
            for chunk in document["chunks"]:
                names.append(path.name)
                offsets.append(chunk["vectorOffsetBytes"] // (DIMENSION * 4))
                section = body[chunk["startCharacter"]:chunk["endCharacter"]]
                terms.append(features(document["title"] + "\n" + chunk["headingPath"] + "\n" + section))
        candidates = vectors[offsets]
        for kind, query, source in cases[skill["skillId"]]:
            started = perf_counter()
            query_vector = encode_batch(tokenizer, session, [(None, "为这个句子生成表示以用于检索相关文章：" + query)])[0]
            semantic = rank_files((candidates * query_vector).sum(axis=1), names)
            keyword = rank_files(keyword_scores(terms, query), names)
            merged_scores = Counter()
            for ranking in (semantic, keyword):
                for rank, name in enumerate(ranking, 61):
                    merged_scores[name] += 1 / rank
            ranking = sorted(merged_scores, key=lambda name: (-merged_scores[name], name))
            times.append((perf_counter() - started) * 1000)
            rank = next(i for i, name in enumerate(ranking, 1) if source in name)
            samples.append((kind, rank))
            if rank > 3:
                print(f"未进前三（第 {rank} 名） {query} → {source}")
    assert len(samples) == 18
    hits = sum(rank <= 3 for _, rank in samples)
    print(f"索引向量 {count} 个，文件前三命中 {hits}/18，电脑检索 p95 {np.percentile(times, 95):.1f} ms")
    if hits < 16:
        raise SystemExit("固定样本未达到前三 16/18")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("assets", type=Path)
    verify(parser.parse_args().assets)
