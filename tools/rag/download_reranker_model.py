#!/usr/bin/env python3
"""下载并校验本地 reranker 模型（bge-reranker-base ONNX 量化版）。

只依赖 Python 标准库，可在 Windows / Linux / macOS 运行；模型文件不进入仓库。
默认下载到用户目录 ~/.ticket-models/bge-reranker-base，可用 --target 或
TICKET_RERANKER_MODEL_DIR 覆盖。已存在的文件跳过下载但仍做大小/SHA-256 校验；
任意下载或校验失败均返回非零退出码并给出中文说明。
"""

from __future__ import annotations

import argparse
import hashlib
import os
import sys
import time
from dataclasses import dataclass
from http.client import HTTPException
from pathlib import Path
from typing import Optional
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen


MODEL_REPOSITORY = "onnx-community/bge-reranker-base-ONNX"
BASE_URL = f"https://huggingface.co/{MODEL_REPOSITORY}/resolve/main"
DEFAULT_DIRECTORY_NAME = ".ticket-models/bge-reranker-base"
CHUNK_SIZE = 1024 * 1024
PROGRESS_STEP = 10 * 1024 * 1024
DOWNLOAD_ATTEMPTS = 3
DOWNLOAD_TIMEOUT_SECONDS = 60


@dataclass(frozen=True)
class ModelFile:
    relative_path: str
    sha256: str
    size: Optional[int]
    required: bool


# 必需文件运行模型即可加载；可选文件用于完整复现上游模型目录与 tokenizer 配置。
FILES = (
    ModelFile(
        relative_path="onnx/model_quantized.onnx",
        sha256="46A1BB4CF46FF1E300D27589D620141FBF04FC0EAF8E7BB6DEA5E044475FF387",
        size=279252659,
        required=True,
    ),
    ModelFile(
        relative_path="tokenizer.json",
        sha256="14917DD757B81BC44D4AF6B028367351702656670C1954E055DABDFCF21593CF",
        size=17082798,
        required=True,
    ),
    ModelFile(
        relative_path="tokenizer_config.json",
        sha256="8F0E65F245D8E127FB2796272E044E0764601B02237F2089B03B24EA317398C4",
        size=None,
        required=False,
    ),
    ModelFile(
        relative_path="config.json",
        sha256="E019267CBD01FFFF9E3994D735B8B7784B95610C5696E66FE4DEBAB9E3B5FF27",
        size=None,
        required=False,
    ),
    ModelFile(
        relative_path="quantize_config.json",
        sha256="9B60B5877B9A1687B5CDDBC06124A974CB7536AF9DBF5295279BF73C3823170C",
        size=None,
        required=False,
    ),
)


class DownloadError(RuntimeError):
    """下载或校验失败。"""


def configure_stdout() -> None:
    for stream in (sys.stdout, sys.stderr):
        reconfigure = getattr(stream, "reconfigure", None)
        if reconfigure is None:
            continue
        try:
            reconfigure(encoding="utf-8", errors="replace")
        except (OSError, ValueError):
            pass


def default_target() -> Path:
    configured = os.environ.get("TICKET_RERANKER_MODEL_DIR", "").strip()
    if configured:
        return Path(configured).expanduser()
    return Path.home() / ".ticket-models" / "bge-reranker-base"


def sha256_of(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(CHUNK_SIZE), b""):
            digest.update(chunk)
    return digest.hexdigest()


def verify_file(path: Path, spec: ModelFile) -> Optional[str]:
    if not path.is_file():
        return "文件不存在"
    if spec.size is not None:
        actual_size = path.stat().st_size
        if actual_size != spec.size:
            return f"大小不匹配（期望 {spec.size} 字节，实际 {actual_size} 字节）"
    actual_sha256 = sha256_of(path)
    if actual_sha256.lower() != spec.sha256.lower():
        return f"SHA-256 不匹配（期望 {spec.sha256}，实际 {actual_sha256}）"
    return None


def remove_partial(path: Path) -> None:
    try:
        path.unlink()
    except FileNotFoundError:
        pass


def download_once(url: str, destination: Path, spec: ModelFile) -> None:
    request = Request(url, headers={"User-Agent": "ticket-system-reranker-downloader/1.0"})
    print(f"[下载] {spec.relative_path} <- {url}")
    with urlopen(request, timeout=DOWNLOAD_TIMEOUT_SECONDS) as response, destination.open("wb") as target:
        downloaded = 0
        next_progress = PROGRESS_STEP
        while True:
            chunk = response.read(CHUNK_SIZE)
            if not chunk:
                break
            target.write(chunk)
            downloaded += len(chunk)
            if downloaded >= next_progress:
                if spec.size is not None:
                    print(f"  已下载 {downloaded / 1024 / 1024:.1f}/{spec.size / 1024 / 1024:.1f} MiB")
                else:
                    print(f"  已下载 {downloaded / 1024 / 1024:.1f} MiB")
                while next_progress <= downloaded:
                    next_progress += PROGRESS_STEP
    print(f"[完成] {spec.relative_path}，{downloaded} 字节")


def download_and_verify(spec: ModelFile, destination: Path) -> None:
    url = f"{BASE_URL}/{spec.relative_path}"
    destination.parent.mkdir(parents=True, exist_ok=True)
    partial = destination.with_name(destination.name + ".part")
    last_error: Optional[BaseException] = None
    for attempt in range(1, DOWNLOAD_ATTEMPTS + 1):
        try:
            remove_partial(partial)
            download_once(url, partial, spec)
        except HTTPError as error:
            last_error = error
            remove_partial(partial)
            # 4xx（限流除外）通常重试无意义，直接报告具体状态码
            if 400 <= error.code < 500 and error.code != 429:
                break
        except (URLError, TimeoutError, OSError, HTTPException) as error:
            last_error = error
            remove_partial(partial)
        else:
            mismatch = verify_file(partial, spec)
            if mismatch is not None:
                remove_partial(partial)
                raise DownloadError(
                    f"下载内容校验失败：{spec.relative_path}，{mismatch}。"
                    "请检查网络/代理后重试，或确认上游模型文件未变更。"
                )
            os.replace(partial, destination)
            print(f"[通过] {destination}（SHA-256 与大小校验通过）")
            return
        if attempt < DOWNLOAD_ATTEMPTS:
            wait_seconds = attempt * 2
            print(f"[重试] {spec.relative_path} 第 {attempt} 次下载失败：{last_error}；"
                  f"{wait_seconds} 秒后重试")
            time.sleep(wait_seconds)
    remove_partial(partial)
    raise DownloadError(
        f"下载失败：{url}，原因：{last_error}。请检查网络连接/代理设置后重试。"
    )


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="下载并校验 bge-reranker-base ONNX 模型（仅使用 Python 标准库）。"
    )
    parser.add_argument(
        "--target",
        type=Path,
        default=None,
        help="模型目录，默认 ~/.ticket-models/bge-reranker-base；"
             "也可通过环境变量 TICKET_RERANKER_MODEL_DIR 指定。",
    )
    parser.add_argument(
        "--verify-only",
        action="store_true",
        help="只校验本地文件，不下载；缺少必需文件或校验失败时返回非零退出码。",
    )
    return parser.parse_args()


def main() -> int:
    configure_stdout()
    args = parse_args()
    target = (args.target.expanduser() if args.target is not None else default_target())
    print(f"模型目录：{target}")
    print(f"模型来源：{MODEL_REPOSITORY}（{BASE_URL}）")
    print("运行模式：" + ("仅校验（--verify-only）" if args.verify_only else "下载缺失文件并校验"))

    failures: list[str] = []
    optional_installed = 0
    for spec in FILES:
        destination = target / spec.relative_path
        if destination.exists() and not destination.is_file():
            message = f"路径不是普通文件：{destination}。请移除该目录/链接后重新运行脚本。"
            print(f"[失败] {message}")
            failures.append(message)
            continue
        if args.verify_only:
            if not destination.is_file():
                if spec.required:
                    message = (f"缺少必需文件：{destination}。"
                               "请去掉 --verify-only 重新运行脚本以下载。")
                    print(f"[失败] {message}")
                    failures.append(message)
                else:
                    print(f"[跳过] 可选文件未安装：{destination}")
                continue
            mismatch = verify_file(destination, spec)
            if mismatch is not None:
                message = (f"校验失败：{destination}，{mismatch}。"
                           "请删除该文件后重新运行脚本下载。")
                print(f"[失败] {message}")
                failures.append(message)
            else:
                print(f"[通过] {destination}")
                if not spec.required:
                    optional_installed += 1
            continue

        if destination.is_file():
            print(f"[跳过下载] 已存在：{destination}，执行校验")
            mismatch = verify_file(destination, spec)
            if mismatch is not None:
                message = (f"校验失败：{destination}，{mismatch}。"
                           "请删除该文件后重新运行脚本下载。")
                print(f"[失败] {message}")
                failures.append(message)
            else:
                print(f"[通过] {destination}")
                if not spec.required:
                    optional_installed += 1
            continue

        if not spec.required:
            print(f"[下载] 可选文件未安装：{destination}")
        try:
            download_and_verify(spec, destination)
            if not spec.required:
                optional_installed += 1
        except DownloadError as error:
            print(f"[失败] {error}")
            failures.append(str(error))

    if failures:
        print(f"[FAIL] reranker 模型校验/下载未通过，共 {len(failures)} 项失败：")
        for failure in failures:
            print(f"  - {failure}")
        return 1
    print(
        f"[OK] reranker 模型就绪：{target}（必需文件 2/2，可选文件 {optional_installed}/3，"
        "SHA-256 校验通过）"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
