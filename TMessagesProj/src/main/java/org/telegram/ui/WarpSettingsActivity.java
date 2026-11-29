package org.telegram.ui;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.messenger.WarpTunnel;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BackDrawable;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeBind;
import org.telegram.ui.Cells.HeaderCell;
import org.telegram.ui.Cells.ShadowSectionCell;
import org.telegram.ui.Cells.TextCheckCell;
import org.telegram.ui.Cells.TextInfoPrivacyCell;
import org.telegram.ui.Cells.TextSettingsCell;
import org.telegram.ui.Components.CubicBezierInterpolator;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;

import tw.nekomimi.nekogram.utils.AlertUtil;

/** Settings screen for the built-in Cloudflare WARP. Open it with a long press on the proxy menu item. */
public class WarpSettingsActivity extends BaseFragment {

    private ListAdapter listAdapter;
    private RecyclerListView listView;

    private int rowCount;
    private int headerRow;
    private int enableRow;
    private int statusRow;
    private int detailRow;
    private int connectionHeaderRow;
    private int modeRow;
    private int modeInfoRow;
    private int udpHeaderRow;
    private int udpStartRow;
    private int udpEndRow;
    private int tcpHeaderRow;
    private int tcpStartRow;
    private int tcpEndRow;
    private int shadow2Row;
    private int telegramHeaderRow;
    private int autoProxyRow;
    private int pauseVpnRow;
    private int telegramInfoRow;
    private int resetRow;
    private int resetInfoRow;

    private int udpCount;
    private int tcpCount;

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            if (listAdapter != null && statusRow >= 0) {
                listAdapter.notifyItemChanged(statusRow);
                listAdapter.notifyItemChanged(detailRow);
            }
            AndroidUtilities.runOnUIThread(this, 1000);
        }
    };

    @Override
    public boolean onFragmentCreate() {
        super.onFragmentCreate();
        for (int i = 0; i < WarpTunnel.wayCount(); i++) {
            if (WarpTunnel.wayIsUdp(i)) {
                udpCount++;
            } else {
                tcpCount++;
            }
        }
        updateRows();
        return true;
    }

    @Override
    public void onFragmentDestroy() {
        super.onFragmentDestroy();
        AndroidUtilities.cancelRunOnUIThread(refresh);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (ApplicationLoader.applicationContext != null) {
            WarpTunnel.userOpened(ApplicationLoader.applicationContext);
        }
        AndroidUtilities.cancelRunOnUIThread(refresh);
        AndroidUtilities.runOnUIThread(refresh, 1000);
        if (listAdapter != null) {
            listAdapter.notifyDataSetChanged();
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        AndroidUtilities.cancelRunOnUIThread(refresh);
    }

    private void updateRows() {
        rowCount = 0;
        headerRow = rowCount++;
        enableRow = rowCount++;
        statusRow = rowCount++;
        detailRow = rowCount++;
        connectionHeaderRow = rowCount++;
        modeRow = rowCount++;
        modeInfoRow = rowCount++;
        udpHeaderRow = rowCount++;
        udpStartRow = rowCount;
        rowCount += udpCount;
        udpEndRow = rowCount;
        tcpHeaderRow = rowCount++;
        tcpStartRow = rowCount;
        rowCount += tcpCount;
        tcpEndRow = rowCount;
        shadow2Row = rowCount++;
        telegramHeaderRow = rowCount++;
        autoProxyRow = rowCount++;
        pauseVpnRow = rowCount++;
        telegramInfoRow = rowCount++;
        resetRow = rowCount++;
        resetInfoRow = rowCount++;
    }

    /** Index in the list of ways for a row in the UDP or TCP block. */
    private int wayForRow(int position) {
        boolean udp = position >= udpStartRow && position < udpEndRow;
        int skip = udp ? position - udpStartRow : position - tcpStartRow;
        for (int i = 0; i < WarpTunnel.wayCount(); i++) {
            if (WarpTunnel.wayIsUdp(i) == udp) {
                if (skip == 0) {
                    return i;
                }
                skip--;
            }
        }
        return -1;
    }

    private String modeText(Context context) {
        if (WarpTunnel.getMask(context) != 0) {
            return "Chosen ways";
        }
        int mode = WarpTunnel.getMode(context);
        return mode == 1 ? "UDP only" : mode == 2 ? "TCP only" : "Automatic";
    }

    @Override
    protected boolean useSimpleActionBar() {
        return true;
    }

    @Override
    public View createView(Context context) {
        setHasOwnBackground(true);
        simpleActionBar.setBackButtonDrawable(new BackDrawable(false));
        simpleActionBar.setTitle("Cloudflare WARP");
        if (parentLayout != null && parentLayout.isLayersLayout()) {
            simpleActionBar.setOccupyStatusBar(false);
        }
        simpleActionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        listAdapter = new ListAdapter(context);

        fragmentView = new FrameLayout(context);
        FrameLayout frameLayout = (FrameLayout) fragmentView;

        listView = new RecyclerListView(context);
        listView.setSections();
        ((DefaultItemAnimator) listView.getItemAnimator()).setDelayAnimations(false);
        ((DefaultItemAnimator) listView.getItemAnimator()).setTranslationInterpolator(CubicBezierInterpolator.DEFAULT);
        listView.setSectionsDrawBackground(true);
        listView.setVerticalScrollBarEnabled(false);
        listView.setLayoutManager(new LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false));
        frameLayout.addView(listView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.TOP | Gravity.LEFT));
        listView.setAdapter(listAdapter);
        listView.setOnItemClickListener((view, position) -> {
            Context ctx = context;
            if (position == enableRow) {
                WarpTunnel.setEnabled(ctx, !WarpTunnel.isEnabled(ctx));
                ((TextCheckCell) view).setChecked(WarpTunnel.isEnabled(ctx));
                listAdapter.notifyItemChanged(statusRow);
            } else if (position == statusRow) {
                WarpTunnel.restart(ctx);
                listAdapter.notifyItemChanged(statusRow);
            } else if (position == modeRow) {
                int mode = WarpTunnel.getMask(ctx) != 0 ? 0 : (WarpTunnel.getMode(ctx) + 1) % 3;
                WarpTunnel.setMode(ctx, mode);
                listAdapter.notifyDataSetChanged();
            } else if ((position >= udpStartRow && position < udpEndRow) || (position >= tcpStartRow && position < tcpEndRow)) {
                int way = wayForRow(position);
                if (way >= 0) {
                    WarpTunnel.toggleWay(ctx, way);
                    listAdapter.notifyDataSetChanged();
                }
            } else if (position == autoProxyRow) {
                WarpTunnel.setAutoProxy(ctx, !WarpTunnel.isAutoProxy(ctx));
                ((TextCheckCell) view).setChecked(WarpTunnel.isAutoProxy(ctx));
            } else if (position == pauseVpnRow) {
                WarpTunnel.setPauseOnVpn(ctx, !WarpTunnel.isPauseOnVpn(ctx));
                ((TextCheckCell) view).setChecked(WarpTunnel.isPauseOnVpn(ctx));
                listAdapter.notifyItemChanged(statusRow);
            } else if (position == resetRow) {
                AlertUtil.showConfirm(getParentActivity(), "Reset WARP account", R.drawable.msg_delete, "Reset", true, () -> {
                    WarpTunnel.resetAccount(ctx);
                    listAdapter.notifyItemChanged(statusRow);
                });
            }
        });

        return fragmentView;
    }

    private class ListAdapter extends RecyclerListView.SelectionAdapter {
        private final static int VIEW_TYPE_SHADOW = 0,
                VIEW_TYPE_TEXT_SETTING = 1,
                VIEW_TYPE_HEADER = 2,
                VIEW_TYPE_TEXT_CHECK = 3,
                VIEW_TYPE_INFO = 4;

        private final Context mContext;

        public ListAdapter(Context context) {
            mContext = context;
        }

        @Override
        public int getItemCount() {
            return rowCount;
        }

        @Override
        public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
            Context ctx = mContext;
            switch (holder.getItemViewType()) {
                case VIEW_TYPE_SHADOW: {
                    break;
                }
                case VIEW_TYPE_TEXT_SETTING: {
                    TextSettingsCell textCell = (TextSettingsCell) holder.itemView;
                    ThemeBind.textColor(textCell.getTextView(), Theme.key_windowBackgroundWhiteBlackText);
                    if (position == statusRow) {
                        textCell.setText("Status: " + WarpTunnel.statusText(ctx), false);
                    } else if (position == modeRow) {
                        textCell.setText("Connection: " + modeText(ctx), false);
                    } else if (position == resetRow) {
                        ThemeBind.textColor(textCell.getTextView(), Theme.key_text_RedRegular);
                        textCell.setText("Reset WARP account", false);
                    }
                    break;
                }
                case VIEW_TYPE_HEADER: {
                    HeaderCell headerCell = (HeaderCell) holder.itemView;
                    if (position == headerRow) {
                        headerCell.setText("WARP");
                    } else if (position == connectionHeaderRow) {
                        headerCell.setText("Connection");
                    } else if (position == udpHeaderRow) {
                        headerCell.setText("UDP ways (fast)");
                    } else if (position == tcpHeaderRow) {
                        headerCell.setText("TCP ways (looks like normal websites)");
                    } else if (position == telegramHeaderRow) {
                        headerCell.setText("Telegram");
                    }
                    break;
                }
                case VIEW_TYPE_TEXT_CHECK: {
                    TextCheckCell checkCell = (TextCheckCell) holder.itemView;
                    if (position == enableRow) {
                        checkCell.setTextAndCheck("Use WARP", WarpTunnel.isEnabled(ctx), false);
                    } else if (position == autoProxyRow) {
                        checkCell.setTextAndCheck("Add and use the WARP proxy automatically", WarpTunnel.isAutoProxy(ctx), true);
                    } else if (position == pauseVpnRow) {
                        checkCell.setTextAndCheck("Pause when VPN connected", WarpTunnel.isPauseOnVpn(ctx), false);
                    } else {
                        int way = wayForRow(position);
                        if (way >= 0) {
                            boolean last = position == udpEndRow - 1 || position == tcpEndRow - 1;
                            checkCell.setTextAndCheck(WarpTunnel.wayLabel(way), ((WarpTunnel.getMask(ctx) >> way) & 1) == 1, !last);
                        }
                    }
                    break;
                }
                case VIEW_TYPE_INFO: {
                    TextInfoPrivacyCell cell = (TextInfoPrivacyCell) holder.itemView;
                    if (position == detailRow) {
                        cell.setText(WarpTunnel.detailText(ctx));
                    } else if (position == modeInfoRow) {
                        cell.setText("Automatic tries every way, UDP first. Tap Status to reconnect. Tap Connection to pick UDP only or TCP only, or tick ways below. WARP then tries only the ticked ones. Changing a setting reconnects WARP.");
                    } else if (position == telegramInfoRow) {
                        cell.setText("Telegram connects directly while a phone-wide VPN is on (if Pause is on), and through WARP the rest of the time.");
                    } else if (position == resetInfoRow) {
                        cell.setText("Forget the free account and make a new one on the next connect. Use this if WARP stops working.");
                    }
                    break;
                }
            }
        }

        @Override
        public void onViewAttachedToWindow(RecyclerView.ViewHolder holder) {
            if (holder.getItemViewType() == VIEW_TYPE_TEXT_CHECK) {
                TextCheckCell checkCell = (TextCheckCell) holder.itemView;
                int position = holder.getAdapterPosition();
                if (position == enableRow) {
                    checkCell.setChecked(WarpTunnel.isEnabled(mContext));
                } else if (position == autoProxyRow) {
                    checkCell.setChecked(WarpTunnel.isAutoProxy(mContext));
                } else if (position == pauseVpnRow) {
                    checkCell.setChecked(WarpTunnel.isPauseOnVpn(mContext));
                } else {
                    int way = wayForRow(position);
                    if (way >= 0) {
                        checkCell.setChecked(((WarpTunnel.getMask(mContext) >> way) & 1) == 1);
                    }
                }
            }
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            int position = holder.getAdapterPosition();
            return position == enableRow || position == statusRow || position == modeRow
                    || position == autoProxyRow || position == pauseVpnRow || position == resetRow
                    || (position >= udpStartRow && position < udpEndRow)
                    || (position >= tcpStartRow && position < tcpEndRow);
        }

        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            View view;
            switch (viewType) {
                case VIEW_TYPE_SHADOW:
                    view = new ShadowSectionCell(mContext);
                    break;
                case VIEW_TYPE_TEXT_SETTING:
                    view = new TextSettingsCell(mContext);
                    ThemeBind.backgroundColor(view, Theme.key_windowBackgroundWhite);
                    break;
                case VIEW_TYPE_HEADER:
                    view = new HeaderCell(mContext);
                    ThemeBind.backgroundColor(view, Theme.key_windowBackgroundWhite);
                    break;
                case VIEW_TYPE_TEXT_CHECK:
                    view = new TextCheckCell(mContext);
                    ThemeBind.backgroundColor(view, Theme.key_windowBackgroundWhite);
                    break;
                case VIEW_TYPE_INFO:
                default:
                    view = new TextInfoPrivacyCell(mContext);
                    break;
            }
            view.setLayoutParams(new RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT));
            return new RecyclerListView.Holder(view);
        }

        @Override
        public int getItemViewType(int position) {
            if (position == shadow2Row) {
                return VIEW_TYPE_SHADOW;
            } else if (position == statusRow || position == modeRow || position == resetRow) {
                return VIEW_TYPE_TEXT_SETTING;
            } else if (position == headerRow || position == connectionHeaderRow || position == udpHeaderRow
                    || position == tcpHeaderRow || position == telegramHeaderRow) {
                return VIEW_TYPE_HEADER;
            } else if (position == enableRow || position == autoProxyRow || position == pauseVpnRow
                    || (position >= udpStartRow && position < udpEndRow)
                    || (position >= tcpStartRow && position < tcpEndRow)) {
                return VIEW_TYPE_TEXT_CHECK;
            } else {
                return VIEW_TYPE_INFO;
            }
        }
    }

    @Override
    public boolean isSupportEdgeToEdge() {
        return true;
    }

    @Nullable
    @Override
    protected RecyclerListView getListViewForSimpleGlass() {
        return listView;
    }
}
