import { Component, inject } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { AppUpdateService } from './core/pwa/app-update.service';

@Component({
  selector: 'app-root',
  imports: [RouterOutlet],
  template: `
    @if (appUpdate.unrecoverable()) {
      <div class="update-banner" role="alert">
        <span>The app must be reloaded (outdated cache). You will be asked to sign in again.</span>
        <button type="button" (click)="appUpdate.reload()">Reload</button>
      </div>
    } @else if (appUpdate.updateAvailable()) {
      <div class="update-banner" role="status">
        <span>A new version is available. Reloading will ask you to sign in again.</span>
        <button type="button" (click)="appUpdate.reload()">Reload</button>
        <button type="button" (click)="appUpdate.dismiss()">Later</button>
      </div>
    }
    <router-outlet />
  `,
  styles: [`
    .update-banner {
      position: relative;
      z-index: 1000;
      display: flex;
      flex-wrap: wrap;
      justify-content: center;
      align-items: center;
      gap: 12px;
      padding: 10px 16px;
      background: #1e3a8a;
      color: #dbeafe;
      font: 600 13px/1.4 system-ui, sans-serif;
    }

    .update-banner button {
      padding: 5px 10px;
      border: 1px solid #93c5fd;
      border-radius: 6px;
      background: transparent;
      color: inherit;
      cursor: pointer;
    }
  `]
})
export class App {
  protected readonly appUpdate = inject(AppUpdateService);
}
