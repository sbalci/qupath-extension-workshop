"""Offline SIGMMA-141M image inference for research, shared by QuPath and Real-Time AI.

Independent PyTorch implementation of the published SIGMMA image branch
(Jeong et al., https://github.com/Lotfollahi-lab/SIGMMA) on UNI2-h
(Chen et al., https://huggingface.co/MahmoodLab/UNI2-h). Obtain both weights
separately under their terms. No spatial encoder, network calls or training.
"""
import argparse
import hashlib
import json
import sys
import zipfile
from contextlib import contextmanager
from pathlib import Path

import numpy as np
from PIL import Image

# SIGMMA-141M release 95a1e781e94a147ba2b860104b312d67e9360c80.
BASE = "pytorch_model.bin"
ADAPTER = "sigmma_140M_step2000_adapter.safetensors"
ASSETS = {
    BASE: (2725669217, "6e077eda234bebc595868d918d3458d9dd32a050199b0ff04443b2f46a0a3b1e"),
    ADAPTER: (242900132, "bab3be18fca72e9cb33f8446bad0ec22b3ea7be7d6131c7430806f133964c3e3"),
}
IMAGE_KEYS = tuple(f"image_emb_s{s}" for s in range(3))


def asset_problems(folder):
    problems = []
    for name, (size, _) in ASSETS.items():
        path = Path(folder) / name
        if not path.is_file():
            problems.append(f"Missing {name}")
        elif path.stat().st_size != size:
            problems.append(f"Unexpected file size for {name}")
    return problems


def _verify(folder):
    problems = asset_problems(folder)
    if problems:
        raise ValueError(", ".join(problems))
    for name, (_, expected) in ASSETS.items():
        digest = hashlib.sha256()
        with (folder / name).open("rb") as stream:
            for block in iter(lambda: stream.read(4 * 1024 * 1024), b""):
                digest.update(block)
        if digest.hexdigest() != expected:
            raise ValueError(f"SHA-256 mismatch for {name}. Check the approved checkpoint version.")


def _backbone(path, device):
    """Read only raw float32 storages of the SHA-pinned UNI2-h archive.

    The published checkpoint's 343 storages were checked byte-for-byte against
    its named tensors. Its position table is a view skipping one prefix row.
    No pickle parsing or checkpoint-provided code is needed at runtime.
    """
    import torch

    d = 1536
    layout = [
        ("reg_token", (1, 8, d)), ("cls_token", (1, 1, d)), ("pos_embed", (1, 257, d)),
        ("patch_embed.proj.weight", (d, 3, 14, 14)), ("patch_embed.proj.bias", (d,)),
    ]
    block = [
        ("norm1.weight", (d,)), ("norm1.bias", (d,)),
        ("attn.qkv.weight", (3 * d, d)), ("attn.qkv.bias", (3 * d,)),
        ("attn.proj.weight", (d, d)), ("attn.proj.bias", (d,)), ("ls1.gamma", (d,)),
        ("norm2.weight", (d,)), ("norm2.bias", (d,)),
        ("mlp.fc1.weight", (8192, d)), ("mlp.fc1.bias", (8192,)),
        ("mlp.fc2.weight", (d, 4096)), ("mlp.fc2.bias", (d,)), ("ls2.gamma", (d,)),
    ]
    for i in range(24):
        layout.extend((f"blocks.{i}.{key}", shape) for key, shape in block)
    layout.extend([("norm.weight", (d,)), ("norm.bias", (d,))])
    state = {}
    with zipfile.ZipFile(path) as archive:
        for index, (name, shape) in enumerate(layout):
            raw = bytearray(archive.read(f"12499/data/{index}"))
            state[name] = torch.frombuffer(raw, dtype=torch.float32).view(shape).to(device)
    state["pos_embed"] = state["pos_embed"][:, 1:]
    return state


class Encoder:
    """The two pinned files determine all architecture and LoRA parameters."""

    def __init__(self, folder, device="auto"):
        import torch
        from safetensors import safe_open

        folder = Path(folder)
        if device == "auto":
            device = "cuda" if torch.cuda.is_available() else "cpu"
        if device not in ("cuda", "cpu"):
            raise ValueError("Select auto, cpu or cuda.")
        if device == "cuda" and not torch.cuda.is_available():
            raise RuntimeError("CUDA unavailable. Use auto or cpu.")
        self.device = device
        _verify(folder)
        self.base = _backbone(folder / BASE, device)
        with safe_open(str(folder / ADAPTER), framework="pt", device="cpu") as source:
            self.adapter = {k: source.get_tensor(k).to(device) for k in source.keys()
                            if k.startswith(("image_encoder.model.", "scale_"))}

    def _lora(self, x, name, op, **kwargs):
        # LoRA alpha/r = 32/16. The patch projection uses a 14x14 A and a 1x1 B.
        prefix = "image_encoder.model." + name
        a = self.adapter[prefix + ".lora_A.default.weight"]
        b = self.adapter[prefix + ".lora_B.default.weight"]
        return (op(x, self.base[name + ".weight"], self.base[name + ".bias"], **kwargs)
                + 2 * op(op(x, a, **kwargs), b))

    def _patches(self, x):
        import torch
        import torch.nn.functional as F

        w = self.base

        def norm(t, key):
            return F.layer_norm(t, (1536,), w[key + ".weight"], w[key + ".bias"], eps=1e-6)

        x = F.interpolate(x, size=(224, 224), mode="bilinear", align_corners=False)
        x = self._lora(x, "patch_embed.proj", F.conv2d, stride=14)
        x = x.flatten(2).transpose(1, 2) + w["pos_embed"]
        x = torch.cat((w["cls_token"], w["reg_token"], x), dim=1)
        for i in range(24):
            p = f"blocks.{i}."
            qkv = self._lora(norm(x, p + "norm1"), p + "attn.qkv", F.linear)
            q, k, v = qkv.reshape(1, x.size(1), 3, 24, 64).permute(2, 0, 3, 1, 4).unbind()
            attn = F.scaled_dot_product_attention(q, k, v).transpose(1, 2).reshape_as(x)
            x = x + w[p + "ls1.gamma"] * self._lora(attn, p + "attn.proj", F.linear)
            hidden = F.linear(norm(x, p + "norm2"), w[p + "mlp.fc1.weight"], w[p + "mlp.fc1.bias"])
            gate, value = hidden.chunk(2, dim=-1)
            update = F.linear(F.silu(gate) * value, w[p + "mlp.fc2.weight"], w[p + "mlp.fc2.bias"])
            x = x + w[p + "ls2.gamma"] * update
        return norm(x, "norm")[:, 9:].transpose(1, 2).contiguous().view(1, 1536, 16, 16)

    def _pool(self, patches, scale, grid):
        import torch.nn.functional as F

        a = self.adapter
        pool = f"scale_pools.{scale}."
        mlp = f"scale_mlps.{scale}."
        regions = F.adaptive_avg_pool2d(patches, grid).flatten(2).permute(2, 0, 1)
        pooled, _ = F.multi_head_attention_forward(
            a[f"scale_queries.{scale}"], regions, regions, 1536, 8,
            a[pool + "in_proj_weight"], a[pool + "in_proj_bias"],
            None, None, False, 0.0, a[pool + "out_proj.weight"], a[pool + "out_proj.bias"],
            training=False,
        )
        x = F.layer_norm(pooled[0], (1536,), a[mlp + "0.weight"], a[mlp + "0.bias"])
        x = F.gelu(F.linear(x, a[mlp + "1.weight"], a[mlp + "1.bias"]))
        x = F.linear(x, a[mlp + "3.weight"], a[mlp + "3.bias"])
        return F.normalize(x, dim=-1)[0]

    def encode(self, rgb):
        import torch

        with torch.inference_mode():
            # Released SIGMMA inputs are RGB in [0, 1] without ImageNet normalization.
            x = torch.tensor(rgb, device=self.device, dtype=torch.float32).permute(2, 0, 1)
            patches = self._patches(x.unsqueeze(0) / 255.0)
            return torch.stack([self._pool(patches, i, grid)
                                for i, grid in enumerate((4, 2, 1))]).cpu().numpy()


def _scores(stream, query):
    """Process a numeric NPY array in bounded chunks without loading pickle objects."""
    fmt = np.lib.format
    version = fmt.read_magic(stream)
    if version not in ((1, 0), (2, 0)):
        raise ValueError("Unsupported reference array format.")
    read_header = fmt.read_array_header_1_0 if version == (1, 0) else fmt.read_array_header_2_0
    shape, fortran, dtype = read_header(stream)
    if (len(shape) != 2 or shape[1] != 512 or not 1 <= shape[0] <= 1_000_000
            or dtype.kind != "f" or dtype.itemsize not in (2, 4, 8) or fortran):
        raise ValueError("Use row-major floating-point reference arrays with shape (1–1000000, 512).")
    scores = np.empty(shape[0], dtype=np.float64)
    for start in range(0, len(scores), 2048):
        target = scores[start:start + 2048]
        data = stream.read(len(target) * 512 * dtype.itemsize)
        rows = np.frombuffer(data, dtype=dtype).reshape(len(target), 512).astype(np.float64)
        lengths = np.linalg.norm(rows, axis=1)
        if not np.isfinite(lengths).all() or (lengths <= 0).any():
            raise ValueError("Each reference vector must be finite and nonzero.")
        target[:] = (rows @ query) / lengths
    if stream.read(1):
        raise ValueError("Unexpected bytes after reference array.")
    return scores


def _matches(reference, modality, vectors):
    with zipfile.ZipFile(reference) as bank:
        total = None
        for s, vector in enumerate(vectors):
            name = f"{modality}_emb_s{s}.npy"
            if bank.namelist().count(name) != 1:
                raise ValueError(f"Expected exactly one {name} in the reference NPZ.")
            with bank.open(name) as stream:
                scores = _scores(stream, vector)
            if total is None:
                total = scores
            elif len(scores) != len(total):
                raise ValueError("All three reference scales must have the same row count.")
            else:
                total += scores
    mean = np.clip(total / 3, -1, 1)
    return [{"row": int(i) + 1, "score": float(mean[i])}
            for i in np.argsort(-mean, kind="stable")[:5]]


def analyze(encoder, rgb, reference=None, modality="spatial"):
    if rgb.shape != (256, 256, 3) or rgb.dtype != np.uint8:
        raise ValueError("Expected one 256 × 256 uint8 RGB field at 0.5 µm/px.")
    if modality not in ("spatial", "image"):
        raise ValueError("Reference modality must be spatial or image.")
    vectors = np.asarray(encoder.encode(np.ascontiguousarray(rgb)), dtype=np.float32)
    if vectors.shape != (3, 512) or not np.allclose(np.linalg.norm(vectors, axis=1), 1, atol=1e-5):
        raise ValueError("Invalid SIGMMA image embeddings.")
    matches = []
    if reference is not None:
        try:
            matches = _matches(reference, modality, vectors.astype(np.float64))
        except (zipfile.BadZipFile, EOFError) as exc:
            raise ValueError("Invalid reference NPZ.") from exc
    return {"model": "SIGMMA-141M", "device": encoder.device, "modality": modality,
            "matches": matches, **dict(zip(IMAGE_KEYS, vectors.tolist()))}


@contextmanager
def _new_file(path):
    stream = Path(path).open("xb")
    try:
        with stream:
            yield stream
    except BaseException:
        Path(path).unlink(missing_ok=True)
        raise


def save_embeddings(path, result):
    with _new_file(path) as stream:
        np.savez_compressed(stream, **{k: np.asarray([result[k]], dtype=np.float32)
                                       for k in IMAGE_KEYS})

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--image", required=True, type=Path, help="256 × 256 RGB PNG, 0.5 µm/px")
    parser.add_argument("--weights", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path, help="New .npz file, plus adjacent .json")
    parser.add_argument("--device", choices=("auto", "cpu", "cuda"), default="auto")
    parser.add_argument("--reference", type=Path)
    parser.add_argument("--modality", choices=("spatial", "image"), default="spatial")
    args = parser.parse_args()
    report = args.output.with_suffix(".json")
    if args.output.suffix != ".npz" or args.output.exists() or report.exists():
        parser.error("Select a new .npz path with an unused .json companion.")
    with Image.open(args.image, formats=["PNG"]) as image:
        if (image.size != (256, 256) or image.mode != "RGB" or image.n_frames != 1
                or image.getexif().get(274, 1) != 1):
            parser.error("Use a single upright 256 × 256 RGB PNG.")
        rgb = np.asarray(image)

    import torch

    torch.set_num_threads(min(8, torch.get_num_threads()))
    try:
        result = analyze(Encoder(args.weights, args.device), rgb, args.reference, args.modality)
    except RuntimeError as exc:
        if args.device != "auto" or "cuda" not in str(exc).lower():
            raise
        print("CUDA failed. Retrying on CPU.", file=sys.stderr)
        result = None
    if result is None:
        result = analyze(Encoder(args.weights, "cpu"), rgb, args.reference, args.modality)
    summary = {k: v for k, v in result.items() if k not in IMAGE_KEYS}
    summary.update(field_um=128, mpp=0.5, reference_used=args.reference is not None)
    payload = json.dumps(summary, indent=2, allow_nan=False)
    with _new_file(report) as stream:
        stream.write((payload + "\n").encode("utf-8"))
        stream.flush()
        save_embeddings(args.output, result)
    print(payload)


if __name__ == "__main__":
    try:
        main()
    except (ImportError, OSError, ValueError, RuntimeError) as error:
        sys.exit(str(error))
