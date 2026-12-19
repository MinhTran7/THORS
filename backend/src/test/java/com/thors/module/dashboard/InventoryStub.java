package com.thors.module.dashboard;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.thors.module.warehouse.service.WarehouseInventory;
import java.util.ArrayList;
import java.util.HashMap;

/** WarehouseInventory giả cho test dashboard: chưa có giá vốn theo sổ kho nên lợi nhuận dùng giá nhập trung bình. */
final class InventoryStub {
    private InventoryStub() {
    }

    static WarehouseInventory noLedgerCosts() {
        WarehouseInventory inventory = mock(WarehouseInventory.class);
        when(inventory.profitCosts()).thenReturn(new WarehouseInventory.ProfitCosts(new HashMap<>(), new ArrayList<>()));
        return inventory;
    }
}
