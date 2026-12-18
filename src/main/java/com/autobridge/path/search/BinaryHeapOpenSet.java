package com.autobridge.path.search;

import java.util.Arrays;

import com.autobridge.path.model.PathNode;

/**
 * 按 {@link PathNode#combinedCost} 比较的二叉最小堆（开放集）。
 *
 * <p>数组实现，节点自带 {@code heapPosition} 下标以支持 O(log n) 的 {@link #update(PathNode)}。
 * {@code heapPosition == -1} 表示节点不在堆中。非线程安全，只在主线程使用。
 */
public final class BinaryHeapOpenSet {

    private static final int DEFAULT_CAPACITY = 64;

    private PathNode[] heap = new PathNode[DEFAULT_CAPACITY];
    private int size;

    public boolean isEmpty() {
        return this.size == 0;
    }

    public int size() {
        return this.size;
    }

    /**
     * 插入节点；要求该节点当前不在堆中（{@code heapPosition == -1}）。
     */
    public void insert(PathNode node) {
        if (node == null) {
            throw new NullPointerException("node");
        }
        if (node.heapPosition() != -1) {
            throw new IllegalStateException("PathNode is already in the open set: " + node);
        }
        if (this.size >= this.heap.length) {
            this.heap = Arrays.copyOf(this.heap, this.heap.length * 2);
        }
        int index = this.size++;
        this.heap[index] = node;
        node.setHeapPosition(index);
        this.siftUp(index);
    }

    /**
     * 节点键值（{@code combinedCost}）变化后恢复堆性质；要求节点已在堆中。
     */
    public void update(PathNode node) {
        if (node == null) {
            throw new NullPointerException("node");
        }
        int index = node.heapPosition();
        if (index == -1) {
            throw new IllegalStateException("PathNode is not in the open set: " + node);
        }
        if (index > 0) {
            int parentIndex = (index - 1) >>> 1;
            if (node.combinedCost < this.heap[parentIndex].combinedCost) {
                this.siftUp(index);
                return;
            }
        }
        this.siftDown(index);
    }

    /**
     * 弹出并返回 {@code combinedCost} 最小的节点；堆为空时返回 {@code null}。
     * 被弹出节点的 {@code heapPosition} 会被重置为 -1。
     */
    public PathNode removeLowest() {
        if (this.size == 0) {
            return null;
        }
        PathNode lowest = this.heap[0];
        int lastIndex = --this.size;
        PathNode last = this.heap[lastIndex];
        this.heap[lastIndex] = null;
        lowest.setHeapPosition(-1);
        if (lastIndex > 0) {
            this.heap[0] = last;
            last.setHeapPosition(0);
            this.siftDown(0);
        }
        return lowest;
    }

    private void siftUp(int index) {
        PathNode node = this.heap[index];
        while (index > 0) {
            int parentIndex = (index - 1) >>> 1;
            PathNode parent = this.heap[parentIndex];
            if (parent.combinedCost <= node.combinedCost) {
                break;
            }
            this.heap[index] = parent;
            parent.setHeapPosition(index);
            index = parentIndex;
        }
        this.heap[index] = node;
        node.setHeapPosition(index);
    }

    private void siftDown(int index) {
        PathNode node = this.heap[index];
        int half = this.size >>> 1;
        while (index < half) {
            int childIndex = (index << 1) + 1;
            PathNode child = this.heap[childIndex];
            int rightIndex = childIndex + 1;
            if (rightIndex < this.size) {
                PathNode right = this.heap[rightIndex];
                if (right.combinedCost < child.combinedCost) {
                    childIndex = rightIndex;
                    child = right;
                }
            }
            if (node.combinedCost <= child.combinedCost) {
                break;
            }
            this.heap[index] = child;
            child.setHeapPosition(index);
            index = childIndex;
        }
        this.heap[index] = node;
        node.setHeapPosition(index);
    }
}
