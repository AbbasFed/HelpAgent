# v1-softmax (Dec 5, 2026)

The decision model on the phone before the multi-emergency work. One answer per message (softmax over 22 cases + none).
Trained on Colab T4 from commit c913013 (bge-small-en-v1.5, 5 epochs): validation top-1 0.946, top-2 0.991, ECE 0.035.
Kept to compare against later models (ml/compare.py) and to fall back to if a new one is weaker.
