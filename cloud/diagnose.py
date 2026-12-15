"""只发送任务标识和异常类型，诊断结果仅供人工复核。"""
import html
import json
import os
from pathlib import Path
import re
import urllib.request


def summarize(log):
    tasks = re.findall(r"^> Task (:[\w:.-]+) FAILED", log, re.M)
    errors = re.findall(r"\b[A-Za-z][\w.]{0,100}(?:Exception|Error)\b", log)
    return sorted(set(tasks + errors))[:30]


if __name__ == "__main__":
    path = Path(os.environ["RUNNER_TEMP"]) / "check.log"
    facts = summarize(path.read_text(errors="replace")) if path.exists() else []
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as report:
        if not facts:
            print("未提取到 Gradle 失败标识，请查看首个失败步骤。", file=report)
            raise SystemExit
        print("失败标识", ", ".join(facts), file=report)
        body = {
            "model": "openai/gpt-4.1-mini",
            "messages": [
                {"role": "system", "content": "用中文为 Android Gradle 项目给出简短排查步骤和复现命令。仅有任务名和异常类型，不要推断确定根因。"},
                {"role": "user", "content": json.dumps(facts)},
            ],
            "max_tokens": 450,
        }
        request = urllib.request.Request(
            "https://models.github.ai/inference/chat/completions",
            data=json.dumps(body).encode(),
            headers={"Authorization": "Bearer " + os.environ["GH_TOKEN"], "Content-Type": "application/json"},
        )
        try:
            with urllib.request.urlopen(request, timeout=45) as response:
                suggestion = json.load(response)["choices"][0]["message"]["content"]
            print("\nAI 排查建议（待复核）\n<pre>" + html.escape(suggestion) + "</pre>", file=report)
        except (OSError, ValueError, KeyError, IndexError, TypeError):
            print("GitHub Models 暂不可用，请检查模型权限和额度。", file=report)
