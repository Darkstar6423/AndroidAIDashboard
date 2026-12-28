package com.george.evedashboardandroid;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Grid adapter listing every launchable app on the device. */
public class AppDrawerAdapter extends BaseAdapter {

    public static final class AppEntry {
        public final String label;
        public final Drawable icon;
        public final ComponentName component;

        AppEntry(String label, Drawable icon, ComponentName component) {
            this.label = label;
            this.icon = icon;
            this.component = component;
        }
    }

    private final LayoutInflater inflater;
    private final List<AppEntry> apps = new ArrayList<>();

    public AppDrawerAdapter(Context context) {
        inflater = LayoutInflater.from(context);
    }

    /** Queries the package manager. Call off the main thread; it can be slow with many apps. */
    public static List<AppEntry> loadApps(Context context) {
        PackageManager pm = context.getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> infos = pm.queryIntentActivities(main, 0);

        List<AppEntry> result = new ArrayList<>();
        String self = context.getPackageName();
        for (ResolveInfo ri : infos) {
            if (self.equals(ri.activityInfo.packageName)) continue;
            result.add(new AppEntry(
                    ri.loadLabel(pm).toString(),
                    ri.loadIcon(pm),
                    new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name)));
        }
        result.sort((a, b) -> a.label.toLowerCase(Locale.ROOT).compareTo(b.label.toLowerCase(Locale.ROOT)));
        return result;
    }

    public void setApps(List<AppEntry> newApps) {
        apps.clear();
        apps.addAll(newApps);
        notifyDataSetChanged();
    }

    @Override public int getCount() { return apps.size(); }
    @Override public AppEntry getItem(int position) { return apps.get(position); }
    @Override public long getItemId(int position) { return position; }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        View v = convertView != null ? convertView : inflater.inflate(R.layout.item_app, parent, false);
        AppEntry app = apps.get(position);
        ((ImageView) v.findViewById(R.id.app_icon)).setImageDrawable(app.icon);
        ((TextView) v.findViewById(R.id.app_label)).setText(app.label);
        return v;
    }
}
