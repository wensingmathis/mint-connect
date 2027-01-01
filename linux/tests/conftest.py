import sys
from pathlib import Path

# Permet d'exécuter pytest depuis la racine sans installation du package.
sys.path.insert(0, str(Path(__file__).parents[1]))
