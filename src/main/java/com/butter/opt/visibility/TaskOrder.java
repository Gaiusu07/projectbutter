package com.butter.opt.visibility;

/** In-place sort of tasks by a precomputed key, largest key first (so the best task sits last). */
public final class TaskOrder {
	private TaskOrder() {
	}

	public static void sortDescending(double[] keys, Object[] items, int n) {
		quicksort(keys, items, 0, n - 1);
	}

	private static void quicksort(double[] k, Object[] o, int lo, int hi) {
		while (hi - lo > 16) {
			int mid = (lo + hi) >>> 1;
			// median of three, as pivot
			if (k[mid] > k[lo]) swap(k, o, mid, lo);
			if (k[hi] > k[lo]) swap(k, o, hi, lo);
			if (k[hi] > k[mid]) swap(k, o, hi, mid);
			double pivot = k[mid];
			int i = lo;
			int j = hi;
			while (i <= j) {
				while (k[i] > pivot) i++;
				while (k[j] < pivot) j--;
				if (i <= j) {
					swap(k, o, i, j);
					i++;
					j--;
				}
			}
			// recurse into the smaller side, loop on the larger
			if (j - lo < hi - i) {
				quicksort(k, o, lo, j);
				lo = i;
			} else {
				quicksort(k, o, i, hi);
				hi = j;
			}
		}
		for (int i = lo + 1; i <= hi; i++) {
			double key = k[i];
			Object item = o[i];
			int j = i - 1;
			while (j >= lo && k[j] < key) {
				k[j + 1] = k[j];
				o[j + 1] = o[j];
				j--;
			}
			k[j + 1] = key;
			o[j + 1] = item;
		}
	}

	private static void swap(double[] k, Object[] o, int a, int b) {
		double tk = k[a];
		k[a] = k[b];
		k[b] = tk;
		Object to = o[a];
		o[a] = o[b];
		o[b] = to;
	}
}
