package com.sap.sse.gwt.client.celltable;

import java.util.Collection;

public interface SortableColumnWithMinMax<T, C> {
    /**
     * Based on the given rows, updates the min/max values for this column. Implementations that do not
     * display a min/max bar may ignore the rows. Triggered when the table updates its rows.
     */
    void updateMinMax(Collection<T> rows);
}
