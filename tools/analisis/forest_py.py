"""Pembaca model hutan dari JSON (padanan Python dari Forest.kt). Dipakai untuk uji paritas dan notebook."""
import json
import numpy as np


class Forest:
    def __init__(self, path):
        d = json.load(open(path)); self.meta = d; self.kelas = d["kelas"]; self.trees = d["hutan"]["trees"]; self.n = len(self.kelas)
        for t in self.trees:
            t["f"] = np.array(t["f"]); t["t"] = np.array(t["t"], np.float32); t["l"] = np.array(t["l"]); t["r"] = np.array(t["r"])

    def proba1(self, x):
        x = np.asarray(x, np.float32); acc = np.zeros(self.n)
        for t in self.trees:
            i = 0
            while t["l"][i] != -1: i = t["l"][i] if x[t["f"][i]] <= t["t"][i] else t["r"][i]
            acc += t["v"][i]
        return acc / len(self.trees)

    def predict(self, F):
        return np.array([int(np.argmax(self.proba1(r))) for r in F], int)
